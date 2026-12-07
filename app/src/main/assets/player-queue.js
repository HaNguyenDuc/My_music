/* [MỤC VI] Player vừa màn hình, vuốt mở hàng phát và kéo đổi thứ tự.
   Danh sách từ MusicService là thứ tự phát thật, kể cả khi bật ngẫu nhiên. */
let queueAmount=0, queueSwipe=null, queueDrag=null, queueKey='',queueSuppressUntil=0;
const queueOpenPlayer=openPlayer,queueUpdatePlayer=updatePlayer,queueLibrary=library,queueBack=window.backInApp;
function queueSet(value,animate=false){
  queueAmount=Math.max(0,Math.min(1,value));let p=$('#player');p.classList.toggle('queueAnimating',animate);p.style.setProperty('--queue-open',queueAmount);p.classList.toggle('queueExpanded',queueAmount>.5);
  let h=$('#queueHandle');if(h){h.setAttribute('aria-expanded',String(queueAmount>.5));h.setAttribute('aria-label',queueAmount>.5?'Thu danh sách sắp phát':'Mở danh sách sắp phát');}
  let list=$('#upNext');if(list)list.inert=queueAmount<.05;
  fitPlayer();
}
function fitPlayer(){
  let c=$('#playerCore'),art=$('#player .bigArt');if(!c||!art)return;
  let used=0;for(let el of c.children){if(el===art||el.classList.contains('playerBackdrop'))continue;let s=getComputedStyle(el);used+=el.getBoundingClientRect().height+(parseFloat(s.marginTop)||0)+(parseFloat(s.marginBottom)||0);}
  const player=$('#player'),ps=getComputedStyle(player),height=(player.clientHeight-(parseFloat(ps.paddingTop)||0)-(parseFloat(ps.paddingBottom)||0))*(1-queueAmount*.45);let available=Math.max(0,height-used-36);art.style.width=Math.max(0,Math.min(c.clientWidth*.86,available,360))+'px';
}
function mountPlayerQueue(){
  const p=$('#player');if(!p.classList.contains('open')||$('#playerCore'))return;
  const core=document.createElement('div');core.id='playerCore';
  for(let el of [...p.children]){if(el.classList.contains('playerBackdrop'))continue;core.append(el);}
  p.append(core);const holder=document.createElement('div');holder.id='upNext';holder.innerHTML='<button id="queueHandle" data-a="toggleUpNext" aria-expanded="false"><span></span><b>Sắp phát</b></button><div id="upNextList" role="list" aria-label="Các bài sắp phát"></div>';p.append(holder);
  queueKey='';queueSet(queueAmount);renderUpcoming();requestAnimationFrame(fitPlayer);
}
function upcomingTracks(){return (state.player.upcoming||[]).map(id=>state.tracks.find(t=>t.id===id&&!t.deleted)).filter(Boolean);}
function renderUpcoming(){
  const list=$('#upNextList');if(!list||queueDrag)return;let ts=upcomingTracks(),key=JSON.stringify([state.player.queueRevision,ts.map(t=>[t.id,t.title,t.artist,t.coverVersion])]);if(key===queueKey)return;queueKey=key;
  const y=list.scrollTop;list.innerHTML=ts.length?ts.map(t=>`<div class="upNextRow" role="listitem" data-queue-id="${t.id}"><button class="upNextSong" data-a="queuePlay" data-id="${t.id}">${art(t)}<span class="info"><strong>${esc(t.title)}</strong><small>${esc(t.artist||'Trên điện thoại')} · ${time(t.duration)}</small></span></button><button class="queueGrip" aria-label="Kéo đổi thứ tự ${esc(t.title)}" title="Giữ và kéo đổi thứ tự">☰</button></div>`).join(''):'<p class="queueEmpty">Không còn bài sắp phát.</p>';list.scrollTop=y;
}
openPlayer=function(){queueOpenPlayer();mountPlayerQueue()};
updatePlayer=function(){queueUpdatePlayer();if($('#player').classList.contains('open')){mountPlayerQueue();renderUpcoming();}};
library=function(){let html=queueLibrary();if(libraryMedia!=='video'&&!selecting&&(libraryMedia!=='karaoke'||orderedTracks().some(t=>!isVideo(t))))html=html.replace('<div id="tracklist"',`<button class="shuffleAll" data-a="shuffleAll">${icon('shuffle')}Phát ngẫu nhiên tất cả</button><div id="tracklist"`);return html;};
window.backInApp=function(){if(!$('#dialog').open&&!$('#panel').classList.contains('open')&&$('#player').classList.contains('open')&&queueAmount>.05){queueSet(0,true);return;}queueBack();};
document.addEventListener('click',e=>{
 if(performance.now()<queueSuppressUntil&&e.target.closest('#player')){e.preventDefault();e.stopImmediatePropagation();return;}
 let b=e.target.closest('[data-a]');if(!b)return;let a=b.dataset.a;if(!['toggleUpNext','shuffleAll','queuePlay'].includes(a))return;e.preventDefault();e.stopImmediatePropagation();
 if(a==='toggleUpNext')queueSet(queueAmount>.5?0:1,true);
 if(a==='queuePlay'){if(safe('queuePlay',{id:b.dataset.id,revision:state.player.queueRevision}))setTimeout(refresh,100);}
 if(a==='shuffleAll'){let ts=orderedTracks().filter(t=>!isVideo(t));if(!ts.length)return toast('Chưa có bài để phát.');let ids=ts.map(t=>t.id);if(ids.length>500){ids=ids.slice(0,500);toast('Phát ngẫu nhiên tối đa 500 bài trong lượt này.');}let index=Math.floor(Math.random()*ids.length);if(safe('play',{ids,index,position:0,shuffle:true}))setTimeout(()=>{refresh();openPlayer()},150);}
},true);
function queueDragFrame(){
 if(!queueDrag)return;let d=queueDrag,list=$('#upNextList'),r=list.getBoundingClientRect();if(d.y<r.top+42)list.scrollTop-=10;else if(d.y>r.bottom-42)list.scrollTop+=10;
 let rows=[...list.querySelectorAll('.upNextRow')];for(let row of rows){if(row===d.row)continue;let box=row.getBoundingClientRect();if(d.y<box.top+box.height/2){list.insertBefore(d.row,row);break;}if(row===rows[rows.length-1])list.append(d.row);}
 d.frame=requestAnimationFrame(queueDragFrame);
}
document.addEventListener('pointerdown',e=>{
 if(e.isPrimary===false||e.button>0||!$('#player').classList.contains('open')||$('#dialog').open||$('#panel').classList.contains('open'))return;
 const grip=e.target.closest('.queueGrip');if(grip){e.preventDefault();e.stopImmediatePropagation();const row=grip.closest('.upNextRow');queueDrag={pointer:e.pointerId,row,y:e.clientY,revision:state.player.queueRevision};row.classList.add('queueDragging');grip.setPointerCapture(e.pointerId);queueDragFrame();return;}
 if(!e.target.closest('#playerCore,#queueHandle')||e.target.closest('input,button:not(#queueHandle),.playerTools'))return;
 e.stopImmediatePropagation();queueSwipe={pointer:e.pointerId,x:e.clientX,y:e.clientY,start:queueAmount,dy:0,moved:false};$('#player').setPointerCapture(e.pointerId);
},true);
document.addEventListener('pointermove',e=>{
 if(queueDrag&&e.pointerId===queueDrag.pointer){queueDrag.y=e.clientY;e.preventDefault();e.stopImmediatePropagation();return;}
 if(!queueSwipe||e.pointerId!==queueSwipe.pointer)return;let d=queueSwipe,dy=e.clientY-d.y,dx=e.clientX-d.x;if(!d.moved&&Math.abs(dy)<8)return;if(!d.moved&&Math.abs(dx)>Math.abs(dy)*1.2)return;d.moved=true;d.dy=dy;e.preventDefault();e.stopImmediatePropagation();
 if(d.start===0&&dy>0){$('#player').classList.add('dragging');$('#player').style.transform=`translateY(${dy}px)`;}else queueSet(d.start-dy/($('#player').clientHeight*.45));
},{capture:true,passive:false});
function finishQueueGesture(e,cancelled){
 if(queueDrag&&e.pointerId===queueDrag.pointer){const d=queueDrag;queueDrag=null;cancelAnimationFrame(d.frame);d.row.classList.remove('queueDragging');queueSuppressUntil=performance.now()+350;if(!cancelled){const ids=[...$('#upNextList').querySelectorAll('[data-queue-id]')].map(r=>r.dataset.queueId);safe('queueReorder',{ids,revision:d.revision});}queueKey='';setTimeout(()=>{refresh();renderUpcoming()},120);e.preventDefault();e.stopImmediatePropagation();return;}
 if(!queueSwipe||e.pointerId!==queueSwipe.pointer)return;let d=queueSwipe;queueSwipe=null;const p=$('#player');p.classList.remove('dragging');p.style.transform='';if(d.moved){queueSuppressUntil=performance.now()+350;if(!cancelled&&d.start===0&&d.dy>Math.min(110,p.clientHeight*.16))p.classList.remove('open');queueSet(cancelled?d.start:queueAmount>.35?1:0,true);e.preventDefault();e.stopImmediatePropagation();}if(p.hasPointerCapture(e.pointerId))p.releasePointerCapture(e.pointerId);
}
document.addEventListener('pointerup',e=>finishQueueGesture(e,false),true);document.addEventListener('pointercancel',e=>finishQueueGesture(e,true),true);
window.addEventListener('resize',()=>requestAnimationFrame(fitPlayer));
