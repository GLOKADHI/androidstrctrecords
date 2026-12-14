import React, {useEffect,useState} from 'react';
import {isDesktopHost,postDesktop,useDesktopRuntime,reportDesktopLayout} from '../../services/DesktopRuntime';

const ids=['WINDOWS_FRONT_CAMERA','IOS_FRONT_CAMERA','IOS_FULL_SCREEN_SHARE'] as const;
export function DesktopMediaSources(){
  const runtime=useDesktopRuntime();
  const [selected,setSelected]=useState<string>(ids[0]);
  const [,tick]=useState(0);
  useEffect(()=>{const timer=setInterval(()=>tick(v=>v+1),1000);return ()=>clearInterval(timer);},[]);
  if(!isDesktopHost)return null;
  const health=runtime.ios_media_health;
  const control=health?.control?.state || 'UNKNOWN';
  const diagnostics=health?.expandable_diagnostics || {};
  const state=runtime.snapshot;
  const now=Date.now()/1000;
  const tiles=ids.map(id=>{
    const source=diagnostics[id],rx=source?.receiver_stats;
    const stamp=id==='IOS_FRONT_CAMERA'?runtime.ios_camera?.last_frame_at:
      id==='IOS_FULL_SCREEN_SHARE'?runtime.ios_screen?.last_frame_at:undefined;
    const age=stamp==null?null:Math.max(0,now-stamp);
    const fresh=age!==null&&age<3;
    const frame=id==='WINDOWS_FRONT_CAMERA'?state?.camera.externalFrameDataUrl:
      id==='IOS_FRONT_CAMERA'&&fresh&&runtime.ios_camera_preview?.jpeg?
        `data:image/jpeg;base64,${runtime.ios_camera_preview.jpeg}`:
      id==='IOS_FULL_SCREEN_SHARE'&&fresh?runtime.ios_screen?.jpeg:null;
    const receiving=id==='WINDOWS_FRONT_CAMERA'?!!frame:!!frame&&fresh;
    return {id,frame:runtime.offline?null:frame,receiving:receiving&&!runtime.offline,
      label:id.replaceAll('_',' '),age,source,rx};
  });
  const label=(id:string)=>{
    const t=tiles.find(t=>t.id===id)!;
    return t.receiving?'RECEIVING':t.source?.classification==='IOS_SHARING_STOPPED_BY_USER'?'STOPPED':
      t.age!==null?'STALLED':'UNKNOWN';
  };
  return <section aria-label="Live monitoring sources" className="shrink-0 border-b border-slate-700 bg-[#0B111B] px-3 py-1">
    <div className="flex flex-wrap gap-x-5 gap-y-1 text-[10px] py-1" aria-live="polite">
      <span>iOS CONTROL: <strong className={control==='CONNECTED'?'text-green-400':'text-amber-300'}>{control}</strong></span>
      {ids.slice(1).map(id=><span key={id}>{id==='IOS_FRONT_CAMERA'?'iOS CAMERA':'iOS SCREEN'}: <strong className={label(id)==='RECEIVING'?'text-green-400':'text-amber-300'}>{label(id)}</strong> · {diagnostics[id]?.receiver_stats?.rx_fps?.toFixed(1)??'—'} FPS</span>)}
    </div>
    <div role="tablist" aria-label="Monitoring source" className="flex sm:hidden gap-1 pb-1">{tiles.map(t=><button type="button" role="tab" aria-selected={selected===t.id} key={t.id} onClick={()=>{setSelected(t.id);reportDesktopLayout();}} className="rounded border border-slate-600 px-2 py-1 text-[9px]">{t.label}</button>)}</div>
    <div className="grid grid-cols-1 sm:grid-cols-3 gap-2">
      {tiles.map(t=><article key={t.id} className={`${selected===t.id?'block':'hidden sm:block'} min-w-0 rounded border border-slate-700 overflow-hidden`}>
        <div className="flex h-[92px] md:h-[116px] bg-black items-center justify-center">
          {t.frame?<img key={t.age===null?t.id:now-t.age} src={t.frame} alt={`Current ${t.label} frame`} className="w-full h-full object-contain" onLoad={()=>{
            if(t.id!=='WINDOWS_FRONT_CAMERA'&&t.age!==null&&t.age<3)postDesktop({type:'MEDIA_RENDERED',source_id:t.id,frame_timestamp:now-t.age});
          }}/>:<p className="text-[10px] text-slate-400 px-3 text-center">{t.source?.classification_reason||'Waiting for current source frames'}</p>}
        </div>
        <div className="px-2 py-1 text-[9px] text-slate-300 truncate" title={t.source?.classification_reason}>
          <strong>{t.label}</strong> · {t.receiving?'Receiving':'Unverified'}<br/>
          Rx {t.rx?.rx_fps?.toFixed(1)??'—'} · Decode {t.rx?.decoded_fps?.toFixed(1)??'—'} · Process {t.rx?.processing_fps?.toFixed(1)??'—'} FPS · Age {t.age===null?'—':`${t.age.toFixed(1)}s`} · {t.rx?.resolution?.join('×')||'—'}
        </div>
      </article>)}
    </div>
  </section>;
}
