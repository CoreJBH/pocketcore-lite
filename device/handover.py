import subprocess,re,time,sys,os,xml.etree.ElementTree as ET
P1='com.corejbh.pocketcorelite.test'; P2='com.corejbh.pocketcorelite.test2'; P=P1; A='com.corejbh.pocketcorelite.MainActivity'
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

def D_(): return f'/data/data/{P}/files/node'
t0=time.time()
def say(*x): print(f'[{time.time()-t0:6.0f}s]',*x)
def heights():
    c=sh('shell',f'wc -c < {D_()}/archive/frames.catalog'); log=sh('shell',f'grep -a UpdateTip {D_()}/data/debug.log | tail -1')
    m=re.search(r'height=(\d+)',log); last=sh('shell',f"tail -c 84 {D_()}/archive/frames.catalog | xxd -p -c 200")
    arch=int(last[:8],16)+int(last[8:16],16) if re.fullmatch('[0-9a-f]{168}',last) else 0
    return (int(m[1]) if m else 0), arch
def packs(): return sh('shell','ls -la /sdcard/Bitcoin/*/ | grep pack')
def pid(name): return sh('shell',f'pidof {name}')
def status(label):
    h,a=heights(); say(label,'tip',h,'archived',a,'app',pid(P),'core',pid('libbitcoind.so'),'use',sh('shell',f'du -sh {D_()}/data {D_()}/archive {D_()}/parents | tr "\\n" " "'),'sdcard',sh('shell','du -sh /sdcard/Bitcoin'),'blk',sh('shell',f'ls {D_()}/data/blocks | grep -c blk')); return h,a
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
for p,f in ((P1,sys.argv[1]),(P2,sys.argv[2])):
    print(sh('install','-r',f)); u=sh('shell','stat','-c','%u',f'/data/data/{p}')
    sh('shell',f"""mkdir -p /data/data/{p}/shared_prefs; echo '<?xml version="1.0" encoding="utf-8"?><map><boolean name="screen_privacy" value="false" /></map>' > /data/data/{p}/shared_prefs/lite-settings.xml; chown -R {u}:{u} /data/data/{p}/shared_prefs; chmod 660 /data/data/{p}/shared_prefs/*; restorecon -R /data/data/{p}/shared_prefs""")
    sh('shell',f'pm grant {p} android.permission.POST_NOTIFICATIONS')
sh('shell','mkdir','-p','/sdcard/Bitcoin')
def files(): return sh('shell','ls -la /sdcard/Bitcoin/*/')
def marks(): return ' '.join(x for x in sh('shell',f'cat {D_()}/handover.properties').split('\n') if '=' in x)
def place():
    tab('START'); time.sleep(3); tap('PICK A FOLDER|PICK ANOTHER',scroll=True); time.sleep(2); tap('Bitcoin'); time.sleep(1); tap('USE THIS FOLDER'); tap('ALLOW'); time.sleep(6)
open_app(); place(); shot('one-place'); sh('shell','input','keyevent','4'); time.sleep(2); tab('NODE'); tab('START')
until(lambda h,a:h>1000,300,'one starts')
seen=[False]
def saving(h,a):
    m=marks()
    if 'saving=20000' in m and not seen[0]: seen[0]=True; print(m); print(texts()[:24]); shot('one-saving')
    return 'saved-to=20000' in m
until(saving,400,'one saves its state'); print(marks()); print(files()); shot('one-saved')
until(lambda h,a:h>21000,200,'one goes on'); print(marks())
tab('NODE'); tab('STOP'); time.sleep(40); print(texts()[:4]); h1=status('one stopped')
P=P2
def look():
    top(); tap('LOOK FOR ARCHIVES',scroll=True,tries=12); time.sleep(8); shot('two-look'); return texts()
def use(who):
    tap('CHECK AND USE',scroll=True,tries=12); shot('two-ask'); tap(who)
    for i in range(40):
        time.sleep(5); t=texts()
        if i in (0,2): print(t)
        if not any(re.search('BUSY',x) for x in t) and not any('\u2026' in x or x.endswith('...') for x in t): break
    top(); t=texts(); print(t); return t
open_app(); place(); shot('two-place'); t=look(); print(t)
part=sh('shell','ls /sdcard/Bitcoin/*/*.part | grep state- | head -1'); print('part',part)
sh('pull',part,'part.bin'); b=bytearray(open('part.bin','rb').read()); b[len(b)//2]^=1; open('bad.bin','wb').write(b); sh('push','bad.bin',part)
t=use('THE OTHER PHONE'); shot('two-refused'); expect(t,'not used','a changed file is refused'); print(sh('shell',f'ls /data/data/{P2}/files /data/data/{P2}/files/node'))
sh('push','part.bin',part); time.sleep(2); look(); t=use('THIS PHONE'); shot('two-taken'); expect(t,'it is right','a right one is used'); print(marks()); print(sh('shell','ls /sdcard/Bitcoin/*/*.claim'))
sh('shell','input','keyevent','4'); time.sleep(2); tab('NODE'); shot('two-before-start'); tab('START'); until(lambda h,a:h>20500,300,'two goes on from 20,000'); print(sh('shell',f'grep -a -c "UpdateTip" {D_()}/data/debug.log')); print(sh('shell',f'grep -a "UpdateTip" {D_()}/data/debug.log | head -2'))
b=heights(); until(lambda h,a:a>b[1]+200,300,'two archives'); tab('SYNC'); shot('two-sync'); print(texts()); tab('NODE'); tab('STOP'); time.sleep(40)
P=P1; open_app(); tab('NODE'); tab('START'); time.sleep(60); status('one again'); print(marks()); tab('SYNC'); print(texts()); shot('one-again')
tap('ARCHIVE LOCATION',scroll=True); time.sleep(8); print(texts()); shot('one-lost'); print(files())
open('logcat.txt','w').write(sh('logcat','-d','-t','4000')); print(sh('logcat','-d','-b','crash')[-5000:]); print('FAILS',fails)
