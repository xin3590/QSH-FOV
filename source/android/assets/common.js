var THEMES=['dark','dim','night','sunset','synthwave','dracula','cyberpunk','nord','coffee','emerald','cupcake','light'];
var ti=0;try{ti=parseInt(localStorage.getItem('qsh_theme')||'0')||0;}catch(e){}
function applyTheme(){ti=((ti%THEMES.length)+THEMES.length)%THEMES.length;document.documentElement.setAttribute('data-theme',THEMES[ti]);try{localStorage.setItem('qsh_theme',ti);}catch(e){}}
function cycleTheme(){ti++;applyTheme();}
applyTheme();
var S={fov:101,mode:0,gmin:30,gmax:80,secure:0,dstat:"",scheme:0};
function notifyHeight(){ if(window.Qsh&&Qsh.setHeight) setTimeout(function(){ try{ Qsh.setHeight(Math.ceil(document.body.getBoundingClientRect().height)); }catch(e){} }, 40); }
window.qshUpdate=function(j){try{var o=JSON.parse(j);if(o){if(window._qshDragging){o.fov=S.fov;}S=o;if(window.onState)onState();}}catch(e){}};
function setFov(v){v=Math.max(30,Math.min(179,Math.round(v)));S.fov=v;if(window.onState)onState();Qsh.setFov(v);}
function stepFov(d){setFov(S.fov+d);}
function toggle(bit){if(bit==1)S.mode^=1;else if(bit==2)S.mode^=2;if(window.onState)onState();Qsh.toggle(bit);}
function setWrite(v){var on=v?1:0;S.mode=on?(S.mode|1):(S.mode&~1);if(window.onState)onState();Qsh.setWrite(on);}
function toggleWrite(){setWrite(!(S.mode&1));}
function once(){Qsh.once();}
function setScheme(v){S.scheme=(v==1)?1:0;if(window.onState)onState();Qsh.setScheme(S.scheme);}
function setSecure(v){S.secure=v?1:0;if(window.onState)onState();Qsh.setSecure(S.secure);}
function stepRange(which,d){if(which=='min'){S.gmin=Math.max(1,Math.min(179,S.gmin+d));}else{S.gmax=Math.max(1,Math.min(179,S.gmax+d));}if(window.onState)onState();Qsh.range(S.gmin,S.gmax);}
function mark(){Qsh.mark();} function exportLog(){Qsh.exportLog();} function minimize(){Qsh.minimize();} function closeBall(){Qsh.closeBall();} function exitApp(){Qsh.exitApp();}
function detectStatusFull(){
 var m=S.mode&2; if(!m) return '检测状态：未开启';
 var d=S.dstat||'';
 if(!d) return '检测状态：检测已开启，等待日志…';
 if(d=='cam') return '检测状态：运行中，已找到相机 FOV 候选';
 if(d=='player') return '检测状态：运行中，已找到本地角色，正在分析候选';
 if(d=='nomatch') return '检测状态：已运行，但还未找到本地角色（请进入训练场/对局）';
 if(d=='nogame') return '检测状态：已运行，但未找到游戏进程（请先启动游戏）';
 if(d=='nobase') return '检测状态：已运行，但未找到 libUE4.so（版本或权限问题）';
 if(d=='data') return '检测状态：运行中，日志已开始记录';
 if(d=='empty') return '检测状态：未收到检测日志（请确认 root 授权）';
 return '检测状态：检测中…';
}
function statusText(){var m=S.mode&3;if(m==2){var d=S.dstat||'';if(d=='cam')return '检测中·有候选';if(d=='player')return '检测中·有角色';if(d=='nomatch')return '检测中·缺角色';if(d=='nogame')return '检测中·缺游戏';if(d=='nobase')return '检测中·缺UE4';if(d=='data')return '检测中·日志正常';if(d=='empty')return '检测中·无日志';return '检测中';}return m==0?'已关闭':(m==1?'写入中':'写入 + 检测');}
function statusClass(){var m=S.mode&3;return m==1?'badge-success':(m==2?'badge-info':(m==3?'badge-warning':'badge-ghost'));}
window.addEventListener('load',function(){ if(window.onState)onState(); Qsh.ready(); });
