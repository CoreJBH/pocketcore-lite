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
print(sh('install','-r',sys.argv[1]))
u=sh('shell','stat','-c','%u',f'/data/data/{P}')
sh('shell',f"""mkdir -p /data/data/{P}/shared_prefs; echo '<?xml version="1.0" encoding="utf-8"?><map><boolean name="screen_privacy" value="false" /></map>' > /data/data/{P}/shared_prefs/lite-settings.xml; chown -R {u}:{u} /data/data/{P}/shared_prefs; chmod 660 /data/data/{P}/shared_prefs/*; restorecon -R /data/data/{P}/shared_prefs""")
sh('shell','mkdir','-p','/sdcard/Bitcoin')
open_app(); shot('permission'); tap('Allow'); time.sleep(3); shot('node-first'); print(texts())
tab('START'); time.sleep(3); t=texts(); print(t); shot('no-place'); expect(t,'Where PocketCore Archive keeps|Archive location','START without a place asks for one')
tap('PICK A FOLDER|PICK ANOTHER',scroll=True); time.sleep(2); tap('Bitcoin'); time.sleep(1); tap('USE THIS FOLDER'); tap('ALLOW'); time.sleep(6); shot('place'); print(texts())
sh('shell','input','keyevent','4'); time.sleep(2); tab('NODE'); tab('START'); time.sleep(15); shot('started'); print(texts())
until(lambda h,a:h>2000,240,'first blocks')
shot('node-running'); tab('SYNC'); shot('sync'); print(texts()); sh('shell','input','swipe','500','1700','500','500','400'); shot('sync2'); print(texts())
until(lambda h,a:a>6000 and len(packs().split())>3,600,'6,000 archived and sent'); shot('sync3')
say('kill everything'); sh('shell',f'kill -9 {pid("libbitcoind.so")} {pid(P)}'); time.sleep(20); status('after the kill'); before=heights()
open_app(); until(lambda h,a:a>before[1]+500,300,'goes on after the kill'); shot('after-kill')
say('unplugged'); sh('shell','dumpsys battery unplug'); time.sleep(30); tab('NODE'); t=texts(); print(t[:20]); shot('unplugged'); expect(t,'Waiting for charger','waits for the charger'); print('core',pid('libbitcoind.so')); h0=heights()[0]; sh('shell','dumpsys battery reset'); time.sleep(45); kept=sh('shell',f'grep -a UpdateTip {D}/data/debug.log | tail -1'); say('before',h0,'after',heights()); print(sh('shell',f'grep -a "Loaded best chain\\|Shutdown" {D}/data/debug.log | tail -6'))
b=heights(); until(lambda h,a:h>b[0]+100 or a>b[1]+200,200,'goes on with the charger')
say('no network'); sh('shell','svc wifi disable; svc data disable'); time.sleep(40); tab('NODE'); t=texts(); print(t[:20]); shot('no-wifi'); expect(t,'Waiting for Wi-Fi','waits for Wi-Fi')
sh('shell','svc wifi enable'); time.sleep(40); b=heights(); until(lambda h,a:h>b[0]+100 or a>b[1]+200,200,'goes on with Wi-Fi')
say('kill the daemon'); sh('shell',f'kill -9 {pid("libbitcoind.so")}'); time.sleep(25); shot('daemon-killed'); print(texts()[:16]); print(sh('shell','df -h /data | tail -1'))
say('place gone'); sh('shell','mv /sdcard/Bitcoin /sdcard/Hidden'); time.sleep(70); tab('SYNC'); t=texts(); print(t); shot('place-gone')
sh('shell','mv /sdcard/Hidden /sdcard/Bitcoin'); n0=len(packs().split('\n')); tab('NODE'); tab('START'); until(lambda h,a:len(packs().split('\n'))>n0,500,'sends again when the place is back'); tab('SYNC'); print(texts()); shot('place-back')
tab('NODE'); tab('STOP'); time.sleep(45); t=texts(); print(t[:20]); expect(t,'STOPPED','stops'); shot('stopped'); print('core',pid('libbitcoind.so')); status('stopped')
print(packs()); sh('pull','/sdcard/Bitcoin','archive'); sh('pull',f'{D}/archive','archive/phone'); sh('pull',f'{D}/parents','archive/parents'); [os.remove('archive/phone/'+f) for f in os.listdir('archive/phone') if f=='items.known']
say('reboot'); sh('reboot'); time.sleep(20); subprocess.run(['adb','wait-for-device','shell','while [ "$(getprop sys.boot_completed)" != 1 ]; do sleep 2; done'],timeout=300); time.sleep(20); sh('root'); time.sleep(5)
open_app(); b=heights(); tab('START'); until(lambda h,a:a>b[1]+200,300,'goes on after a reboot'); print(sh('shell',f'grep -a "Loaded best chain\\|Shutdown" {D}/data/debug.log | tail -8')); shot('after-reboot')
for i,name in enumerate(('EXPLORE','SETTINGS')):
    tab(name)
    for j in range(6 if name=='SETTINGS' else 2): shot(f'{name}{j}'); sh('shell','input','swipe','500','1700','500','500','400'); time.sleep(1)
open('logcat.txt','w').write(sh('logcat','-d','-t','4000')); open('debug.log','w').write(sh('shell',f'tail -400 {D}/data/debug.log'))
print(sh('logcat','-d','-b','crash')[-4000:]); print('FAILS',fails)
