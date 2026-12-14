"""Shared floating capture affordance for the existing EXE dashboard HTML."""

CAPTURE_HTML = r'''
<style>
#srCapturePage{position:static;z-index:auto;display:flex;align-items:center;gap:6px;flex:none;min-height:32px;padding:4px 8px;border:1px solid var(--border);border-radius:9px;background:var(--surface-raised);color:var(--text-secondary);font-family:inherit;font-size:.7rem;font-weight:650;box-shadow:none;white-space:nowrap;cursor:pointer}
#srCapturePage:hover{border-color:var(--border-focus);color:var(--primary);background:var(--surface-hover)}
#srCapturePage:focus-visible{outline:2px solid #72e9b2;outline-offset:3px}
#srCapturePage:disabled{cursor:progress;opacity:.7}
#srCaptureFeedback{position:fixed;right:20px;bottom:140px;z-index:2147483001;max-width:min(420px,85vw);padding:12px 16px;border-radius:12px;background:#182720;color:#e8f8ef;font:13px system-ui;overflow-wrap:anywhere}
.sr-page-capturing #srCapturePage,.sr-page-capturing #srCaptureFeedback{visibility:hidden!important}
@media(max-width:640px){#srCapturePage{width:30px;height:30px;min-height:30px;justify-content:center;padding:4px}#srCapturePage .sr-capture-label{display:none}}
</style>
<button id="srCapturePage" type="button" title="Scroll through this page and save its complete image" aria-label="Capture complete StrictRecords page"><span aria-hidden="true">▣</span><span class="sr-capture-label">Capture</span></button>
<div id="srCaptureFeedback" role="status" aria-live="polite" hidden></div>
<script>
(()=>{
 const button=document.getElementById('srCapturePage'),feedback=document.getElementById('srCaptureFeedback');let busy=false;
 const topbar=document.querySelector('.topbar-right-controls');
 const botButton=document.getElementById('strictbotOpenButton');
 if(topbar&&button)topbar.insertBefore(button,botButton||topbar.firstChild);
 const paint=()=>new Promise(r=>requestAnimationFrame(()=>requestAnimationFrame(r)));
 async function settledScroll(element,top){const result=element.scrollTo({top,behavior:'instant'});if(result&&typeof result.then==='function')await result;await paint();}
 button.addEventListener('click',async()=>{
  if(busy)return;busy=true;button.disabled=true;feedback.hidden=false;feedback.textContent='Scrolling through this page…';
  const saved=[];let restoreStyles=[];const rootPosition=[window.scrollX,window.scrollY];
  try{
   if(!window.pywebview?.api?.capture_full_page)throw new Error('Open this page inside the StrictRecords desktop application to save a full-page image.');
   await document.fonts.ready;
   const visible=e=>{const r=e.getBoundingClientRect();return r.width>0&&r.height>0&&getComputedStyle(e).visibility!=='hidden'};
   const scrollers=[...document.querySelectorAll('body *')].filter(e=>visible(e)&&e.clientHeight>120&&e.scrollHeight>e.clientHeight+2&&/(auto|scroll)/.test(getComputedStyle(e).overflowY));
   const target=scrollers.sort((a,b)=>b.clientWidth*b.clientHeight-a.clientWidth*a.clientHeight)[0]||document.scrollingElement;
   saved.push([target,target.scrollLeft,target.scrollTop]);
   let previousHeight=0;
   for(let pass=0;pass<3;pass++){
    const height=target.scrollHeight;if(height>250000)throw new Error('This page is too long for a single image; use a smaller filtered range.');
    for(let y=0;y<height;y+=Math.max(300,target.clientHeight)){feedback.textContent=`Capturing page · ${Math.min(100,Math.round(y/height*100))}%`;await settledScroll(target,y);}
    if(height===previousHeight)break;previousHeight=height;
   }
   await settledScroll(target,0);
   // Expand the existing scroll surface and its ancestors, preserving original styles exactly.
   const expand=new Set([document.documentElement,document.body]);let p=target;
   while(p&&p!==document.documentElement){expand.add(p);p=p.parentElement;}
   for(const e of expand){restoreStyles.push([e,e.getAttribute('style')]);e.style.setProperty('height','auto','important');e.style.setProperty('max-height','none','important');e.style.setProperty('overflow-y','visible','important');e.style.setProperty('min-height','0','important');e.style.setProperty('flex-shrink','0','important');}
   document.documentElement.classList.add('sr-page-capturing');await paint();
   const width=Math.max(document.documentElement.scrollWidth,document.body.scrollWidth),height=Math.max(document.documentElement.scrollHeight,document.body.scrollHeight);
   const result=await window.pywebview.api.capture_full_page(width,height);
   if(!result?.success)throw new Error(result?.error||'Page capture did not finish.');
   feedback.textContent='Saved complete page: '+result.path;
  }catch(error){feedback.textContent=error.message||'Unable to capture this page.';}
  finally{
   for(const [element,style]of restoreStyles){if(style===null)element.removeAttribute('style');else element.setAttribute('style',style);}
   document.documentElement.classList.remove('sr-page-capturing');await paint();
   for(const [e,x,y]of saved)e.scrollTo({left:x,top:y,behavior:'instant'});window.scrollTo({left:rootPosition[0],top:rootPosition[1],behavior:'instant'});
   button.disabled=false;busy=false;
  }
 });
})();
</script>
'''


def augment(html):
    return html.replace('</body>',CAPTURE_HTML+'\n</body>') if 'id="srCapturePage"' not in html else html
