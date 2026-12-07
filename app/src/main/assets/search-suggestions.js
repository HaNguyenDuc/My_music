'use strict';
/* [VI] Gợi ý khi gõ: debounce 350ms, không gửi lúc IME đang ghép chữ; chống kết quả cũ. */
let suggestionTimer=0,suggestionPoll=0,suggestionToken=0,suggestionComposing=false,suggestionValues=[],suggestionIndex=-1;
function suggestionBox(){let box=$('#searchSuggestions');if(!box){const input=$('#ytSearch');if(!input)return null;box=document.createElement('div');box.id='searchSuggestions';box.className='searchSuggestions';box.setAttribute('role','group');box.setAttribute('aria-label','Gợi ý tìm kiếm');input.closest('.urlbox').after(box);}return box;}
function stopSuggestions(clear=true){clearTimeout(suggestionTimer);clearTimeout(suggestionPoll);suggestionToken++;suggestionValues=[];suggestionIndex=-1;$('#searchSuggestions')?.remove();if(clear)safe('suggestionsClear');}
function localSuggestionValues(q){let h;try{h=call('searchHistory')}catch(e){return []}if(!h.enabled)return [];return (h.entries||[]).map(v=>v.query).filter(v=>v&&(!q||v.toLocaleLowerCase().includes(q.toLocaleLowerCase()))).slice(0,4);}
function drawSuggestions(q,remote=[],status=''){
 const input=$('#ytSearch');if(document.activeElement!==input||input.value.trim()!==q)return;
 const local=localSuggestionValues(q),seen=new Set();suggestionValues=[];for(const text of [...local,...remote]){const key=String(text).toLocaleLowerCase();if(!seen.has(key)&&text){seen.add(key);suggestionValues.push(String(text));}if(suggestionValues.length===8)break;}
 const box=suggestionBox();if(!box)return;suggestionIndex=-1;
 box.innerHTML=suggestionValues.map((text,i)=>`<button type="button" data-suggestion="${i}">${icon(local.includes(text)?'clock':'search')}<span>${esc(text)}</span>${icon('next')}</button>`).join('')+(status==='loading'?'<small>Đang lấy gợi ý…</small>':status==='error'&&!suggestionValues.length?'<small>Chưa lấy được gợi ý. Bạn vẫn có thể bấm Tìm.</small>':'');
 box.hidden=!box.innerHTML;
}
function updateSuggestions(){
 clearTimeout(suggestionTimer);clearTimeout(suggestionPoll);const token=++suggestionToken,input=$('#ytSearch');if(!input||document.activeElement!==input||suggestionComposing)return;
 const q=input.value.trim();drawSuggestions(q);if(q.length<1){safe('suggestionsClear');return;}
 suggestionTimer=setTimeout(()=>{if(token!==suggestionToken||document.activeElement!==input)return;if(!safe('suggestionsRequest',{query:q}))return;drawSuggestions(q,[],'loading');
  const poll=()=>{if(token!==suggestionToken||document.activeElement!==input||input.value.trim()!==q)return;let result;try{result=call('suggestionsState')}catch(e){return;}if(result.query===q){drawSuggestions(q,result.items||[],result.status);if(result.status!=='loading')return;}suggestionPoll=setTimeout(poll,90);};poll();
 },120);
}
function chooseSuggestion(index){const value=suggestionValues[index],input=$('#ytSearch');if(!value||!input)return;input.value=value;youtubeQuery=value;stopSuggestions();searchYouTube();input.blur();}
document.addEventListener('input',e=>{if(e.target.id==='ytSearch')updateSuggestions();});
document.addEventListener('compositionstart',e=>{if(e.target.id==='ytSearch'){suggestionComposing=true;stopSuggestions();}});
document.addEventListener('compositionend',e=>{if(e.target.id==='ytSearch'){suggestionComposing=false;updateSuggestions();}});
document.addEventListener('focusin',e=>{if(e.target.id==='ytSearch')updateSuggestions();});
document.addEventListener('focusout',e=>{if(e.target.id==='ytSearch')stopSuggestions();});
document.addEventListener('pointerdown',e=>{if(e.target.closest('#searchSuggestions button'))e.preventDefault();},true);
document.addEventListener('click',e=>{const b=e.target.closest('#searchSuggestions [data-suggestion]');if(b){e.preventDefault();e.stopImmediatePropagation();chooseSuggestion(Number(b.dataset.suggestion));}else if(e.target.closest('[data-a="ytClear"]')){const input=$('#ytSearch');youtubeQuery='';selectedSearchClip=null;if(input){input.value='';input.dispatchEvent(new Event('input',{bubbles:true}));input.blur();}stopSuggestions();}else if(e.target.closest('[data-a="youtubeSearch"]'))stopSuggestions();},true);
document.addEventListener('keydown',e=>{if(e.target.id!=='ytSearch'||e.isComposing)return;if(['ArrowDown','ArrowUp'].includes(e.key)&&suggestionValues.length){e.preventDefault();suggestionIndex=(suggestionIndex+(e.key==='ArrowDown'?1:-1)+suggestionValues.length)%suggestionValues.length;document.querySelectorAll('#searchSuggestions button').forEach((b,i)=>b.classList.toggle('suggestionActive',i===suggestionIndex));$('#searchSuggestions .suggestionActive')?.scrollIntoView({block:'nearest'});}if(e.key==='Enter'){if(suggestionIndex>=0){e.preventDefault();e.stopImmediatePropagation();chooseSuggestion(suggestionIndex);}else stopSuggestions();}if(e.key==='Escape')stopSuggestions();},true);
document.addEventListener('visibilitychange',()=>{if(document.hidden)stopSuggestions();});
