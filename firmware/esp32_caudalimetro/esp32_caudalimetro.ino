// Medidor de agua con CAUDALIMETRO (sensor de pulsos tipo YF-S201) - ESP32
// El ESP32 cuenta los pulsos, calcula L/min y litros totales EL SOLO,
// y sirve el tablero en su propia pagina web (laptop o celular).
//
// No necesita librerias extra: todo viene con el soporte de ESP32 para Arduino.
//
// CONEXIONES (ver README.md):
//   Rojo   del sensor -> VIN / 5V del ESP32
//   Negro  del sensor -> GND
//   Amarillo -> resistencia 10k -> GPIO27 ;  GPIO27 -> resistencia 15k -> GND
//
// COMO ENTRAR:
//   - Si se conecta a tu WiFi:  http://medidoragua.local  (o la IP que sale en el Monitor Serie)
//   - Si no encuentra tu WiFi, crea su propia red:
//        Red: MedidorAgua   Clave: agua1234   ->  http://192.168.4.1

#include <WiFi.h>
#include <WebServer.h>
#include <ESPmDNS.h>
#include <Preferences.h>

// ======== CONFIGURA AQUI ========
// El nombre y la clave de tu WiFi van en secretos.h (no se sube a git).
// Primera vez: copia secretos.ejemplo.h como secretos.h y pon tus datos.
#include "secretos.h"
const char* AP_NOMBRE   = "MedidorAgua";     // red propia si no hay WiFi
const char* AP_CLAVE    = "agua1234";        // minimo 8 caracteres

const int   PIN_SENSOR  = 27;      // cable amarillo (a traves del divisor)
const float PPL_INICIAL = 450.0;   // pulsos por litro. YF-S201 = 450. Se corrige calibrando con cubeta
const int   PERIODO_MS  = 200;     // cada cuanto se recalcula el caudal (5 veces por segundo)
const int   VENTANA     = 5;       // promedia las ultimas 5 mediciones = 1 segundo (suaviza)
// ================================

WebServer server(80);
Preferences prefs;

volatile uint32_t pulsosISR = 0;        // los cuenta la interrupcion
volatile uint32_t ultimoPulsoUs = 0;

float pulsosPorLitro = PPL_INICIAL;
float hz = 0, caudal = 0;               // pulsos por segundo y L/min
double totalL = 0;                      // litros acumulados
uint32_t pulsosTotales = 0;             // contador para calibrar
double segFlujo = 0;
uint32_t pulsosAntes = 0;
unsigned long ultimoMs = 0, ultimoGuardado = 0;

extern const char PAGINA[] PROGMEM;

void IRAM_ATTR alPulso() {
  uint32_t ahora = micros();
  if (ahora - ultimoPulsoUs > 1000) {   // ignora rebotes de menos de 1 ms
    pulsosISR = pulsosISR + 1;
    ultimoPulsoUs = ahora;
  }
}

void calcular() {
  unsigned long ahora = millis();
  float dtSeg = (ahora - ultimoMs) / 1000.0;
  ultimoMs = ahora;

  noInterrupts();
  uint32_t p = pulsosISR;
  interrupts();
  uint32_t nuevos = p - pulsosAntes;
  pulsosAntes = p;

  pulsosTotales += nuevos;
  totalL += nuevos / pulsosPorLitro;
  if (nuevos > 0) segFlujo += dtSeg;

  // promedio movil del ultimo segundo: caudal suave sin perder rapidez
  static uint32_t bufP[VENTANA] = {0};
  static float    bufT[VENTANA] = {0};
  static int idx = 0;
  bufP[idx] = nuevos; bufT[idx] = dtSeg; idx = (idx + 1) % VENTANA;
  uint32_t sumaP = 0; float sumaT = 0;
  for (int i = 0; i < VENTANA; i++) { sumaP += bufP[i]; sumaT += bufT[i]; }
  hz     = sumaT > 0 ? sumaP / sumaT : 0;
  caudal = hz * 60.0 / pulsosPorLitro;

  static int cuentaSerial = 0;
  if (++cuentaSerial >= 5) {   // al Monitor Serie solo una vez por segundo
    cuentaSerial = 0;
    Serial.printf("pulsos/s: %.1f   L/min: %.2f   total: %.3f L\n", hz, caudal, totalL);
  }

  // guarda el total cada minuto para no perderlo si se va la luz
  if (ahora - ultimoGuardado > 60000) {
    prefs.putDouble("total", totalL);
    ultimoGuardado = ahora;
  }
}

void apiDatos() {
  char json[200];
  snprintf(json, sizeof(json),
    "{\"hz\":%.2f,\"q\":%.3f,\"total\":%.4f,\"pulsos\":%lu,\"seg\":%.1f,\"ppl\":%.2f}",
    hz, caudal, totalL, (unsigned long)pulsosTotales, segFlujo, pulsosPorLitro);
  server.sendHeader("Access-Control-Allow-Origin", "*");
  server.send(200, "application/json", json);
}

void apiAjustes() {
  if (server.hasArg("ppl")) {
    float v = server.arg("ppl").toFloat();
    if (v > 0) { pulsosPorLitro = v; prefs.putFloat("ppl", v); }
  }
  server.send(200, "text/plain", "ok");
}

void apiReset() {
  totalL = 0; segFlujo = 0;
  prefs.putDouble("total", 0);
  server.send(200, "text/plain", "ok");
}

void setup() {
  Serial.begin(115200);

  prefs.begin("caudalim", false);
  pulsosPorLitro = prefs.getFloat("ppl", PPL_INICIAL);
  totalL         = prefs.getDouble("total", 0);

  pinMode(PIN_SENSOR, INPUT);   // el divisor (15k a GND) ya fija el nivel
  attachInterrupt(digitalPinToInterrupt(PIN_SENSOR), alPulso, FALLING);

  // 1) intenta tu WiFi
  WiFi.mode(WIFI_STA);
  WiFi.setSleep(false);   // sin ahorro de energia: responde al instante (quita los tirones)
  WiFi.begin(WIFI_NOMBRE, WIFI_CLAVE);
  Serial.print("Conectando a "); Serial.print(WIFI_NOMBRE);
  unsigned long t0 = millis();
  while (WiFi.status() != WL_CONNECTED && millis() - t0 < 15000) { delay(500); Serial.print("."); }

  if (WiFi.status() == WL_CONNECTED) {
    Serial.println("\nConectado. Abre: http://" + WiFi.localIP().toString() + "  o  http://medidoragua.local");
  } else {
    // 2) si no, crea su propia red
    WiFi.mode(WIFI_AP);
    WiFi.softAP(AP_NOMBRE, AP_CLAVE);
    Serial.println("\nNo encontre tu WiFi. Conectate a la red '" + String(AP_NOMBRE) +
                   "' (clave " + AP_CLAVE + ") y abre http://192.168.4.1");
  }
  // se anuncia en la red para que la app lo encuentre sola
  if (MDNS.begin("medidoragua")) {
    MDNS.addService("http", "tcp", 80);
    MDNS.addServiceTxt("http", "tcp", "tipo", "medidoragua");
  }

  server.on("/", []() { server.send_P(200, "text/html", PAGINA); });
  server.on("/api", apiDatos);
  server.on("/set", apiAjustes);
  server.on("/reset", apiReset);
  server.begin();
  ultimoMs = millis();
}

unsigned long ultimoCalculo = 0;
void loop() {
  server.handleClient();
  if (millis() - ultimoCalculo >= PERIODO_MS) {
    ultimoCalculo = millis();
    calcular();
  }
}

// ===================== PAGINA WEB =====================
const char PAGINA[] PROGMEM = R"rawliteral(
<!DOCTYPE html>
<html lang="es"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Medidor de agua</title>
<style>
:root{--bg:#0f1720;--card:#17212d;--line:#24313f;--txt:#e6edf3;--sub:#8b9bab;--agua:#38bdf8;--volt:#fbbf24;--ok:#34d399;--bad:#f87171}
*{box-sizing:border-box}body{margin:0;font-family:system-ui,Segoe UI,Roboto,sans-serif;background:var(--bg);color:var(--txt)}
header{display:flex;gap:12px;align-items:center;padding:14px 18px;border-bottom:1px solid var(--line)}
h1{font-size:19px;margin:0 auto 0 0}.estado{display:flex;align-items:center;gap:8px;color:var(--sub);font-size:14px}
.punto{width:10px;height:10px;border-radius:50%;background:var(--bad)}.punto.on{background:var(--ok);box-shadow:0 0 8px var(--ok)}
button,input{font:inherit;color:var(--txt);background:#0b121a;border:1px solid var(--line);border-radius:8px;padding:8px 12px}
button{cursor:pointer;background:#1e2b3a}button:hover{border-color:var(--agua)}
main{padding:16px;display:grid;gap:14px;max-width:1200px;margin:auto}
.kpis{display:grid;grid-template-columns:repeat(auto-fit,minmax(160px,1fr));gap:14px}
.card{background:var(--card);border:1px solid var(--line);border-radius:14px;padding:14px}
.lbl{color:var(--sub);font-size:12px;text-transform:uppercase;letter-spacing:.05em}
.big{font-size:40px;font-weight:700;font-variant-numeric:tabular-nums;margin-top:4px}.big small{font-size:16px;color:var(--sub);font-weight:500;margin-left:5px}
#vHz{color:var(--volt)}#vCaudal,#vTotal{color:var(--agua)}canvas{width:100%;height:260px;display:block}
.fila{display:flex;flex-wrap:wrap;gap:14px;align-items:end}.campo{display:flex;flex-direction:column;gap:4px;font-size:13px;color:var(--sub)}
.campo input{width:140px}.nota{color:var(--sub);font-size:13px;line-height:1.5}
.leyenda{display:flex;gap:14px;font-size:13px;color:var(--sub);margin-bottom:8px}
.leyenda span::before{content:"";display:inline-block;width:12px;height:3px;margin-right:6px;vertical-align:middle;background:currentColor}
</style></head><body>
<header><h1>&#128167; Medidor de agua</h1><div class="estado"><div class="punto" id="punto"></div><span id="txtEstado">Conectando...</span></div></header>
<main>
<section class="kpis">
 <div class="card"><div class="lbl">Caudal</div><div class="big" id="vCaudal">0.00<small>L/min</small></div></div>
 <div class="card"><div class="lbl">Total</div><div class="big" id="vTotal">0.000<small>L</small></div></div>
 <div class="card"><div class="lbl">Pulsos por segundo</div><div class="big" id="vHz">0<small>Hz</small></div></div>
 <div class="card"><div class="lbl">Tiempo con flujo</div><div class="big" id="vTiempo">0:00</div></div>
</section>
<section class="card"><div class="leyenda"><span style="color:var(--agua)">Caudal (L/min)</span><span>ultimos 60 s</span></div><canvas id="g"></canvas></section>
<section class="card"><div class="lbl" style="margin-bottom:10px">Ajustes (se guardan en el ESP32)</div>
 <div class="fila">
  <label class="campo">Pulsos por litro<input id="ppl" type="number" step="0.1"></label>
  <button id="btnGuardar">Guardar</button><button id="btnReset">Poner total en cero</button><button id="btnCsv">Descargar CSV</button>
 </div></section>
<section class="card"><div class="lbl" style="margin-bottom:10px">Calibracion con cubeta</div>
 <div class="fila"><button id="btnCalIni">1 &middot; Empezar</button>
  <label class="campo">Litros reales<input id="litros" type="number" step="0.1" placeholder="ej. 10"></label>
  <button id="btnCalFin">2 &middot; Terminar y calcular</button><span class="nota" id="calTxt"></span></div>
 <p class="nota">Presiona Empezar, llena una cubeta de volumen conocido, escribe los litros y presiona Terminar.</p></section>
</main>
<script>
const $=i=>document.getElementById(i);let datos=[],u=null,calIni=null,ajCargados=false,fallos=0;const log=[];
async function pedir(){
 try{const r=await fetch('/api',{cache:'no-store'});u=await r.json();fallos=0;
  const t=performance.now();datos.push({t,q:u.q});while(datos.length&&datos[0].t<t-60000)datos.shift();
  log.push([new Date().toISOString(),u.hz,u.q,u.total]);if(log.length>200000)log.shift();
  if(!ajCargados){$('ppl').value=u.ppl;ajCargados=true;}
  estado(true);}catch(e){if(++fallos>3)estado(false);}
 setTimeout(pedir,200);}
function estado(on){$('punto').classList.toggle('on',on);$('txtEstado').textContent=on?'En vivo':'Sin conexion';}
$('btnGuardar').onclick=()=>fetch('/set?ppl='+$('ppl').value);
$('btnReset').onclick=()=>{if(confirm('Poner el total en cero?'))fetch('/reset');};
$('btnCalIni').onclick=()=>{if(!u)return;calIni=u.pulsos;$('calTxt').textContent='Calibrando... deja correr el agua.';};
$('btnCalFin').onclick=()=>{const L=parseFloat($('litros').value);
 if(calIni===null){$('calTxt').textContent='Primero presiona Empezar.';return;}
 if(!(L>0)){$('calTxt').textContent='Escribe los litros.';return;}
 const p=u.pulsos-calIni;if(p<=0){$('calTxt').textContent='No se detectaron pulsos.';return;}
 const ppl=p/L;$('ppl').value=ppl.toFixed(1);fetch('/set?ppl='+ppl.toFixed(2));calIni=null;
 $('calTxt').textContent='Listo: '+ppl.toFixed(1)+' pulsos por litro (guardado en el ESP32)';};
$('btnCsv').onclick=()=>{const c='fecha_hora,pulsos_s,caudal_Lmin,total_L\n'+log.map(r=>r.join(',')).join('\n');
 const a=document.createElement('a');a.href=URL.createObjectURL(new Blob([c],{type:'text/csv'}));a.download='medidor_agua.csv';a.click();};
const cv=$('g'),ctx=cv.getContext('2d');
function dibujar(){const d=devicePixelRatio||1,W=cv.clientWidth,H=cv.clientHeight;if(cv.width!==W*d){cv.width=W*d;cv.height=H*d;}
 ctx.setTransform(d,0,0,d,0,0);ctx.clearRect(0,0,W,H);const now=performance.now(),L=40,R=10,B=18,T=8;
 const mQ=Math.max(1,...datos.map(x=>x.q))*1.15;
 ctx.strokeStyle='#24313f';ctx.fillStyle='#8b9bab';ctx.font='11px system-ui';ctx.lineWidth=1;
 for(let i=0;i<=4;i++){const y=T+(H-T-B)*i/4;ctx.beginPath();ctx.moveTo(L,y);ctx.lineTo(W-R,y);ctx.stroke();
  ctx.textAlign='right';ctx.fillText((mQ*(1-i/4)).toFixed(1),L-5,y+4);}
 ctx.strokeStyle='#38bdf8';ctx.lineWidth=2;ctx.beginPath();
 datos.forEach((p,i)=>{const x=L+(W-L-R)*(1-(now-p.t)/60000),y=T+(H-T-B)*(1-p.q/mQ);i?ctx.lineTo(x,y):ctx.moveTo(x,y);});ctx.stroke();
 if(u){$('vHz').innerHTML=u.hz.toFixed(0)+'<small>Hz</small>';$('vCaudal').innerHTML=u.q.toFixed(2)+'<small>L/min</small>';
  $('vTotal').innerHTML=u.total.toFixed(u.total<100?3:1)+'<small>L</small>';const s=Math.floor(u.seg);
  $('vTiempo').innerHTML=Math.floor(s/60)+':'+String(s%60).padStart(2,'0')+'<small>min</small>';}
 requestAnimationFrame(dibujar);}
pedir();dibujar();
</script></body></html>
)rawliteral";
