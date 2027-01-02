import subprocess,re,time,sys,os,xml.etree.ElementTree as ET
P='com.corejbh.pocketcorelite.test'; A='com.corejbh.pocketcorelite.MainActivity'
def sh(*a,check=False,t=120):
    r=subprocess.run(['adb',*a],capture_output=True,text=True,timeout=t); return (r.stdout+r.stderr).strip()
def dump():
    for _ in range(6):
        sh('shell','uiautomator','dump','/sdcard/u.xml'); x=sh('shell','cat','/sdcard/u.xml')
        i=x.find('<?xml')
        try: return [n.attrib for n in ET.fromstring(x[i:]).iter('node')]
        except Exception: time.sleep(1)
    return []
def texts(): return [n['text'] or n['content-desc'] for n in dump() if n['text'] or n['content-desc']]
n=[0]
def shot(name):
    n[0]+=1; os.makedirs('shots',exist_ok=True)
    with open(f'shots/{n[0]:02d}-{name}.png','wb') as f: f.write(subprocess.run(['adb','exec-out','screencap','-p'],capture_output=True).stdout)
def find(pat): 
    for a in dump():
        if re.fullmatch(pat,a['text'] or a['content-desc'] or '',re.I): return a
def tap(pat,tries=8,scroll=False):
    for i in range(tries):
        a=find(pat)
        if a:
            x1,y1,x2,y2=map(int,re.findall(r'\d+',a['bounds'])); sh('shell','input','tap',str((x1+x2)//2),str((y1+y2)//2)); time.sleep(1.5); return True
        if scroll: sh('shell','input','swipe','500','1500','500','800','300')
        time.sleep(1)
    print('!! not found',pat,texts()); shot('missing'); return False
def top(): 
    for _ in range(4): sh('shell','input','swipe','500','700','500','1900','150')
    time.sleep(1)
def state(label,wait=None):
    top()
    for _ in range(12):
        t=texts()
        if 'BUSY' not in t and (wait is None or any(re.search(wait,x) for x in t)): break
        time.sleep(1)
    print('==',label); [print('   ',x) for x in t[:40]]; shot(label.replace(' ','-')); return t
fails=[]
def expect(t,pat,label):
    ok=any(re.search(pat,x) for x in t); print('  ','OK  ' if ok else 'FAIL',label); ok or fails.append(label)
def openapp(): sh('shell','am','start','-W','-n',f'{P}/{A}'); time.sleep(3)
def pick(folder,volume=None):
    tap('PICK A FOLDER|PICK ANOTHER',scroll=True); time.sleep(2)
    if volume: tap('Show roots'); shot('roots'); print('   roots',texts()); tap(volume)
    time.sleep(1); tap(folder); time.sleep(1); shot('picker'); tap('USE THIS FOLDER'); tap('ALLOW'); time.sleep(2)

D=f'/data/data/{P}/files/node'
t0=time.time()
def say(*x): print(f'[{time.time()-t0:6.0f}s]',*x)
def heights():
    c=sh('shell',f'wc -c < {D}/archive/frames.catalog'); log=sh('shell',f'grep -a UpdateTip {D}/data/debug.log | tail -1')
    m=re.search(r'height=(\d+)',log); last=sh('shell',f"tail -c 84 {D}/archive/frames.catalog | xxd -p -c 200")
    arch=int(last[:8],16)+int(last[8:16],16) if re.fullmatch('[0-9a-f]{168}',last) else 0
    return (int(m[1]) if m else 0), arch
def packs(): return sh('shell','ls -la /sdcard/Bitcoin/*/ | grep pack')
def pid(name): return sh('shell',f'pidof {name}')
def status(label):
    h,a=heights(); say(label,'tip',h,'archived',a,'app',pid(P),'core',pid('libbitcoind.so'),'use',sh('shell',f'du -sh {D}/data {D}/archive {D}/parents | tr "\\n" " "'),'sdcard',sh('shell','du -sh /sdcard/Bitcoin'),'blk',sh('shell',f'ls {D}/data/blocks | grep -c blk')); return h,a
def until(what,seconds,label):
    end=time.time()+seconds
    while time.time()<end:
        v=status(label)
        if what(*v): return True
        time.sleep(10)
    fails.append(label+' took too long'); return False
def tab(name): tap(name); time.sleep(1)
def open_app():
    sh('shell','am','start','-W','-n',f'{P}/{A}'); time.sleep(6)
print(sh('root')); time.sleep(3); sh('wait-for-device'); time.sleep(10)
for k in ('window_animation_scale','transition_animation_scale','animator_duration_scale'): sh('shell','settings','put','global',k,'0')
sh('shell','svc data disable; svc wifi disable'); time.sleep(4); sh('shell','svc wifi enable'); time.sleep(20); sh('shell','svc','power','stayon','true'); sh('shell','dumpsys','deviceidle','disable')
V=sys.argv[1]; SEED=True; print('seed',SEED,sh('install','-r','new.apk' if SEED else 'old.apk'))
u=sh('shell','stat','-c','%u',f'/data/data/{P}')
sh('shell',f"""mkdir -p /data/data/{P}/shared_prefs; echo '<?xml version="1.0" encoding="utf-8"?><map><boolean name="screen_privacy" value="false" /></map>' > /data/data/{P}/shared_prefs/lite-settings.xml; chown -R {u}:{u} /data/data/{P}/shared_prefs; chmod 660 /data/data/{P}/shared_prefs/*; restorecon -R /data/data/{P}/shared_prefs""")
sh('shell','mkdir','-p','/sdcard/Bitcoin')
open_app(); shot('permission'); tap('Allow'); time.sleep(3); shot('node-first'); print(texts())
tab('START'); time.sleep(3); t=texts(); print(t); shot('no-place'); expect(t,'Where PocketCore Archive keeps|Archive location','START without a place asks for one')
tap('PICK A FOLDER|PICK ANOTHER',scroll=True); time.sleep(2); tap('Bitcoin'); time.sleep(1); tap('USE THIS FOLDER'); tap('ALLOW'); time.sleep(6); shot('place'); print(texts())
N=f'/data/data/{P}/files/node'
def wait_idle():
    for _ in range(20):
        if find('NODE') and find('SYNC'): return
        if not find('BUSY'): sh('shell','input','keyevent','4')
        time.sleep(3)

def cpu(p):
    if not p: return 0
    t=sh('shell',f'cat /proc/{p.split()[0]}/stat').rsplit(') ',1)[-1].split(); return (int(t[11])+int(t[12]))/100 if len(t)>12 else 0
def conns():
    return len([l for l in sh('shell',"cat /proc/net/tcp /proc/net/tcp6 | grep ':208D 01'").split('\n') if l.strip()])
sh('shell','dumpsys battery set ac 1'); sh('shell','dumpsys battery set temp 250')
wait_idle(); tab('NODE'); tab('START'); time.sleep(20); shot('started'); until(lambda h,a:h>3000,300,'first blocks'); time.sleep(30)
def phase(label,seconds=75,settle=75):
    time.sleep(settle); c,p=pid('libbitcoind.so'),pid(P); c0,p0=cpu(c),cpu(p); h0,a0=heights(); t=time.time(); lo=99
    while time.time()-t<seconds: lo=min(lo,conns()); time.sleep(3)
    d=time.time()-t; h1,a1=heights(); r=dict(core=(cpu(c)-c0)/d*100,app=(cpu(p)-p0)/d*100,blocks=(h1-h0)/d,archived=(a1-a0)/d,peers=lo,tip=h1)
    say(label,' '.join(f'{k} {v:.1f}' for k,v in r.items()),'same core',pid('libbitcoind.so')==c); return r
res={}
for c in (25,35,42,25):
    sh('shell',f'dumpsys battery set temp {c*10}'); k=f'{c}C'+('-again' if f'{c}C' in res else ''); res[k]=phase(k); top(); tab('NODE'); t=texts(); print('   ',[x for x in t if re.search('%|°C|peers|PEERS',x)][:12]); shot(k)
expect(['x'] if res['42C']['blocks']>0 else [],'x','the height rises at 42 degrees'); expect(['x'] if all(r['peers']>0 for r in res.values()) else [],'x','peers stay connected all the time')
expect(['x'] if res['42C']['core']<.35*res['25C']['core'] else [],'x','Core does much less at 42'); expect(['x'] if res['25C-again']['core']>.6*res['25C']['core'] else [],'x','it comes back')
sh('shell','cmd thermalservice override-status 4'); r=phase('critical',60,75); top(); print('   ',texts()[:30]); shot('critical'); expect(['x'] if r['archived']==0 and r['peers']>0 else [],'x','critical: the archive rests, the peers stay')
sh('shell','cmd thermalservice reset'); r=phase('after',60,90); expect(['x'] if r['blocks']>0 and r['archived']>0 and r['peers']>0 else [],'x','it goes on by itself'); shot('after')
# STOP while Core is held back, and an app that is killed then.
sh('shell','dumpsys battery set temp 420'); time.sleep(100); tab('NODE'); top(); b=time.time(); tab('STOP')
while pid('libbitcoind.so') and time.time()-b<120: time.sleep(1)
say('STOP took',round(time.time()-b,1)); expect(['x'] if time.time()-b<60 else [],'x','STOP works at 42 degrees')
tab('START'); time.sleep(90); sh('shell','kill -9 '+pid(P)); time.sleep(5); say('after the app was killed: core',pid('libbitcoind.so'),sh('shell','cat /proc/$(pidof libbitcoind.so)/stat | cut -c1-40')); open_app(); time.sleep(60); tab('NODE'); top()
if not pid('libbitcoind.so'): tab('START'); time.sleep(40)
h0=heights()[0]; sh('shell','dumpsys battery set temp 250'); expect(['x'] if until(lambda h,a:h>h0+50,240,'on again') else [],'x','it starts again after the app was killed')
print('FAILS',fails); print(sh('logcat','-d','-s','PocketCoreArchive')[-5000:]); print(sh('logcat','-d','-b','crash')[-3000:]); print(sh('shell','logcat -d | grep -i "avc.*sig" | tail -5'))
open('logcat.txt','w').write(sh('logcat','-d','-t','4000')); open('debug.log','w').write(sh('shell',f"grep -av UpdateTip {D}/data/debug.log | tail -600"))
