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
V=sys.argv[1]; print(sh('install','-r','new.apk' if V=='new' else 'old.apk'))
u=sh('shell','stat','-c','%u',f'/data/data/{P}')
sh('shell',f"""mkdir -p /data/data/{P}/shared_prefs; echo '<?xml version="1.0" encoding="utf-8"?><map><boolean name="screen_privacy" value="false" /></map>' > /data/data/{P}/shared_prefs/lite-settings.xml; chown -R {u}:{u} /data/data/{P}/shared_prefs; chmod 660 /data/data/{P}/shared_prefs/*; restorecon -R /data/data/{P}/shared_prefs""")
sh('shell','mkdir','-p','/sdcard/Bitcoin')
open_app(); shot('permission'); tap('Allow'); time.sleep(3); shot('node-first'); print(texts())
tab('START'); time.sleep(3); t=texts(); print(t); shot('no-place'); expect(t,'Where PocketCore Archive keeps|Archive location','START without a place asks for one')
tap('PICK A FOLDER|PICK ANOTHER',scroll=True); time.sleep(2); tap('Bitcoin'); time.sleep(1); tap('USE THIS FOLDER'); tap('ALLOW'); time.sleep(6); shot('place'); print(texts())
sh('shell','input','keyevent','4'); time.sleep(2); tab('NODE'); tab('START'); time.sleep(15); shot('started'); print(texts())

def net():
    l=sh('shell',f"grep -a 'SetNetworkActive' {D}/data/debug.log | tail -1"); return 'true' not in l and 'false' in l
for _ in range(20):
    if find('NODE') and find('SYNC'): break
    if not find('BUSY'): sh('shell','input','keyevent','4')
    time.sleep(3)
if not pid('libbitcoind.so'): tab('NODE'); top(); tab('START'); time.sleep(15); shot('started2')
if not until(lambda h,a:h>2000,300,'first blocks'): print(texts()); shot('nothing'); print(sh('logcat','-d','-s','PocketCoreArchive')[-3000:]); sys.exit(1)

def stop_time(label):
    e=time.time()
    while pid('libbitcoind.so') and time.time()-e<240: time.sleep(.3)
    say('STOP',label,'took',round(time.time()-e,1))
def whole(name):
    """Every text of a tab, from top to bottom."""
    tab(name); top(); seen=[]; 
    for i in range(14):
        t=texts(); new=[x for x in t if x not in seen]; seen+=new; shot(f'{name}-{i}')
        if not new: break
        sh('shell','input','swipe','500','1600','500','700','400'); time.sleep(1)
    print('TEXTS',name); [print('   ',x) for x in seen]; return seen

def sums(): return dict(reversed(l.split()) for l in sh('shell','cd /sdcard/Bitcoin; find . -name "*.pack" -o -name "*.list" | xargs sha256sum').split('\n') if len(l.split())==2)
def upgrade():
    until(lambda h,a:a>90000 and len(sums())>=3,1500,'0.3.0 archives'); tab('SYNC'); top(); print(texts()); shot('old-sync'); tab('NODE')
    before=sums(); h,a=heights(); say('0.3.0 is at',h,a,'files',len(before)); print(sh('shell','dumpsys','package',P,'|','grep','-i','versionCode'))
    print('install',sh('install','-r','new.apk')); say('installed over it'); print(sh('shell','dumpsys','package',P,'|','grep','-i','versionCode')); time.sleep(8)
    print('catalog after the install',heights()); open_app(); time.sleep(5); shot('new-first'); print(texts()[:16]); tab('NODE'); top()
    if not pid('libbitcoind.so'): tab('START'); time.sleep(20)
    shot('new-running'); ok=until(lambda h2,a2:a2>=a+15000 and h2>h,1200,'0.3.1 goes on'); after=sums()
    say('files before',len(before),'after',len(after),'unchanged',sum(after.get(k)==v for k,v in before.items())); print('UPGRADE','OK' if ok and all(after.get(k)==v for k,v in before.items()) else 'FAIL',(h,a),'->',heights()); tab('SYNC'); top(); print(texts()); shot('new-sync')
if V=='upgrade': upgrade()
else:
    start=time.time(); last=None; since=time.time(); stuck=0; pauses=0; was=False; seen=False
    while time.time()-start<1500:
        h,a=heights(); off=net(); count=len(packs().split('\n')) if packs() else 0
        if off and not was: pauses+=1
        if off and not seen: seen=True; say('first pause'); tab('NODE'); top(); print(texts()[:16]); shot('pause-node'); tab('SYNC'); print(texts()); shot('pause-sync'); tab('NODE')
        was=off; now=(h,a,count)
        if now!=last: last=now; since=time.time()
        say('tip',h,'archived',a,'packs',count,'network','OFF' if off else 'on','pauses',pauses,sh('shell',f'du -sh {D}/data/blocks {D}/archive | tr "\\n" " "'),'still',int(time.time()-since))
        if off and time.time()-since>240:
            stuck+=1; say('STUCK, nothing has moved for four minutes'); tab('NODE'); top(); print(texts()[:24]); shot('stuck-node'); tab('SYNC'); print(texts()); shot('stuck-sync')
            if stuck==2: break
            tab('NODE'); top(); tab('STOP'); time.sleep(40); tab('START'); time.sleep(40); say('after STOP and START', heights(), 'network', 'OFF' if net() else 'on'); since=time.time()
        if h>192000: break
        time.sleep(12)
    print('RESULT stuck',stuck,'pauses',pauses,'at',heights())

if V!='old':
    words=[x for name in ('NODE','SYNC','EXPLORE','SETTINGS') for x in whole(name)]
    bad=[x for x in words if re.search('prun|sample',x,re.I)]; say('WORDS with prune or sample:',bad)
    top()
tab('NODE'); top(); tab('STOP'); stop_time('while running'); time.sleep(5)
for delay in (0,.3,.7,1.2,2,4):
    top(); tab('START')
    for _ in range(300):
        if pid('libbitcoind.so'): break
        time.sleep(.05)
    time.sleep(delay); a=find('STOP')
    if not a: say('no STOP button after',delay); time.sleep(15); a=find('STOP')
    if a: x1,y1,x2,y2=map(int,re.findall(r'\d+',a['bounds'])); sh('shell','input','tap',str((x1+x2)//2),str((y1+y2)//2)); print('   ',sh('shell',f"tail -n 1 {D}/data/debug.log")[:150]); stop_time(f'{delay}s after the start')
    time.sleep(6)
print(sh('logcat','-d','-s','PocketCoreArchive')[-3000:])
if V=='upgrade': os.system('adb pull /sdcard/Bitcoin archive'); os.system(f'adb pull {D}/archive archive/phone')
open('logcat.txt','w').write(sh('logcat','-d','-t','4000')); open('debug.log','w').write(sh('shell',f"grep -av UpdateTip {D}/data/debug.log | tail -600"))
print(sh('logcat','-d','-b','crash')[-3000:])
