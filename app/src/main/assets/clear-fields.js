'use strict';
/* [VI] Nút × dùng chung cho ô tìm kiếm/link và tên ngắn. Không áp dụng cho lời dài,
 * mật khẩu, số, thanh tua hoặc checkbox. Xem 26_NUT_XOA_NOI_DUNG.md. */
const clearFieldIds=new Set(['ytSearch','search','url','lyricsTitle','lyricsArtist','editTitle','editArtist','playlistName','bulkPlaylistName','trimTitle']);
function enhanceClearFields(root=document){
 const inputs=[];if(root.matches?.('input'))inputs.push(root);if(root.querySelectorAll)inputs.push(...root.querySelectorAll('input'));
 for(const input of inputs){
  if(!clearFieldIds.has(input.id)||!['text','search','url'].includes(input.type)||input.closest('.clearableField'))continue;
  const focused=document.activeElement===input,wrapper=document.createElement('div'),button=document.createElement('button');wrapper.className='clearableField';
  if(!input.hasAttribute('placeholder'))input.setAttribute('placeholder',' ');
  button.type='button';button.className='clearFieldButton';button.setAttribute('aria-label','Xóa nội dung');button.setAttribute('aria-controls',input.id);button.innerHTML=icon('close');
  input.before(wrapper);wrapper.append(input,button);if(focused)input.focus({preventScroll:true});
 }
}
// Chỉ theo dõi node mới: hỗ trợ popup và tab được cache mà không quét liên tục.
const clearFieldsObserver=new MutationObserver(records=>{for(const record of records)for(const node of record.addedNodes)if(node.nodeType===1)enhanceClearFields(node);});
clearFieldsObserver.observe(document.body,{childList:true,subtree:true});
enhanceClearFields();
document.addEventListener('pointerdown',e=>{if(e.target.closest('.clearFieldButton'))e.preventDefault();},true);
document.addEventListener('click',e=>{
 const button=e.target.closest('.clearFieldButton');if(!button)return;e.preventDefault();e.stopImmediatePropagation();const input=button.parentElement.querySelector('input');if(!input||input.disabled||input.readOnly)return;
 input.value='';input.dispatchEvent(new Event('input',{bubbles:true}));
 if(input.id==='ytSearch'){youtubeQuery='';selectedSearchClip=null;if(safe('youtubeSearchClear'))refreshYouTubeSearch();}
 input.focus({preventScroll:true});
},true);
