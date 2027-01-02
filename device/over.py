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
V=sys.argv[1]; SEED=os.path.exists('seed/node.tar'); print('seed',SEED,sh('install','-r','new.apk' if SEED else 'old.apk'))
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
if SEED:
    wait_idle(); sh('shell','am','force-stop',P); time.sleep(2)
    mine=dict(l.split('=',1) for l in sh('shell',f'cat {N}/place.properties').split('\n') if '=' in l); print(mine)
    sh('push','seed/node.tar','/data/local/tmp/node.tar',t=600); sh('push','seed/place.tar','/data/local/tmp/place.tar',t=600)
    sh('shell',f'cp {N}/place.properties /data/local/tmp/mine; rm -rf {N}/archive /sdcard/Bitcoin/*; tar xf /data/local/tmp/node.tar -C {N}; tar xf /data/local/tmp/place.tar -C /sdcard/Bitcoin; rm /data/local/tmp/*.tar',t=600)
    folder=[l for l in sh('shell',f'cat {N}/place.properties').split('\n') if l.startswith('folder=')][0].strip()
    sh('shell',f"sed 's/^folder=.*/{folder}/' /data/local/tmp/mine > {N}/place.properties; chown -R {u}:{u} {N}; restorecon -R {N}")
    print(sh('shell',f'cat {N}/place.properties; ls -la {N} {N}/archive /sdcard/Bitcoin/*')); open_app()

def sums(where='/sdcard/Bitcoin'): return dict(reversed(l.split()) for l in sh('shell',f'cd {where}; find . -type f | xargs sha256sum',t=300).split('\n') if len(l.split())==2)
def folders(): return sh('shell','ls /sdcard/Bitcoin').split()
def prop(f,k): return ([l.split('=',1)[1].strip() for l in sh('shell',f'cat {N}/{f}').split('\n') if l.startswith(k+'=')] or [''])[0]
def net():
    l=sh('shell',f"grep -a 'SetNetworkActive' {D}/data/debug.log | tail -1"); return 'true' not in l and 'false' in l
def button(pat):
    a=find(pat); return a is not None
old=folders()[0]; before=sums(); print('seeded',old,len(before),'files',prop('place.properties','folder'))
# 1. The folder is gone, as after the owner threw it away.
sh('shell','am','force-stop',P); sh('shell','mkdir -p /sdcard/Hidden; mv /sdcard/Bitcoin/'+old+' /sdcard/Hidden/'); open_app(); tab('NODE'); time.sleep(6); top()
t=state('gone-before-start'); expect(t,'not in its place any more','it is said before START'); expect(t,'^START OVER$','START OVER is offered on the NODE tab')
if not pid('libbitcoind.so'): tab('START')
time.sleep(60); a0=heights()[1]; top(); t=state('gone-running'); expect(t,'GO ON WITHOUT','the running node asks'); time.sleep(30)
expect(['same'] if heights()[1]==a0 else ['grew'],'same','nothing is archived meanwhile'); expect(['off'] if net() else [],'off','no new blocks meanwhile')
# 2. It comes back.
sh('shell',f'mv /sdcard/Hidden/{old} /sdcard/Bitcoin/'); print('back'); e=time.time(); good=False
while time.time()-e<240 and not good: time.sleep(10); top(); good=any('are missing from the archive, the first at block' in x for x in texts())
expect(['ok'] if good else [],'ok','a folder that is back is noticed'); say('after',int(time.time()-e),'s'); shot('back')
tap('GO ON WITHOUT'); time.sleep(2); shot('go-on'); e=time.time()
while time.time()-e<120 and net(): time.sleep(5)
expect([] if net() else ['on'],'on','GO ON WITHOUT brings new blocks again')
sh('shell',f"sed -i '/gaps/d' {N}/handover.properties"); print(sh('shell',f'cat {N}/handover.properties'))
# 3. A file that ends too early, as 0.3.0 left them.
tab('STOP'); 
for _ in range(40):
    if not pid('libbitcoind.so'): break
    time.sleep(3)
pack=[l.split()[-1] for l in sh('shell',f'ls /sdcard/Bitcoin/{old}').split('\n') if '.pack' in l][1]
sh('shell',f'cd /sdcard/Bitcoin/{old}; truncate -s -1000000 {pack}'); cut=sums(); sh('shell','am','force-stop',P); open_app(); tab('NODE'); time.sleep(6); top()
t=state('short'); expect(t,'blocks are missing from the archive','missing blocks are counted'); tab('SYNC'); time.sleep(2); page=state('short-sync'); expect(page,'.','sync tab')
tab('NODE'); top(); tap('START OVER'); time.sleep(1); shot('dialog'); print(texts()); tap('CANCEL'); time.sleep(1); expect(['same'] if prop('place.properties','folder')==old else [],'same','CANCEL changes nothing')
tap('START OVER'); time.sleep(1)
b=[a for a in dump() if (a['text'] or '')=='START OVER'][-1]; x1,y1,x2,y2=map(int,re.findall(r'\d+',b['bounds'])); sh('shell','input','tap',str((x1+x2)//2),str((y1+y2)//2)); time.sleep(25); state('started-over')
new=prop('place.properties','folder'); print('new folder',new,folders()); expect(['x'] if new!=old and new.startswith('pocketcore-archive-') else [],'x','a new folder')
until(lambda h,a:a>20000,900,'the new archive grows')
expect(['x'] if pid('libbitcoind.so') else [],'x','the node started by itself')
now=sums(); expect(['same'] if all(now.get(k)==v for k,v in cut.items()) else [],'same','the old folder is untouched'); print('folders',folders())
top(); t=state('new-running'); expect([] if any('START OVER' in x for x in t) else ['x'],'x','the notice is gone'); tab('SYNC'); top(); state('new-sync')
# 4. Switched off in the middle of clearing.
sh('shell','am','force-stop',P); time.sleep(5); sh('shell','pkill -9 libbitcoind.so')
sh('shell',f"sed -i '/starting-over/d' {N}/handover.properties; echo 'starting-over=pocketcore-archive-0badcafe' >> {N}/handover.properties; rm -rf {N}/archive; chown -R {u}:{u} {N}/handover.properties; restorecon {N}/handover.properties")
open_app(); time.sleep(25); print(sh('shell',f'ls {N}; cat {N}/handover.properties')); expect(['x'] if prop('place.properties','folder')=='pocketcore-archive-0badcafe' and prop('handover.properties','starting-over')=='' else [],'x','clearing is finished at the next start')
tab('NODE'); top()
if not pid('libbitcoind.so'): tab('START')
until(lambda h,a:a>3000,600,'and it begins again')
print('FAILS',fails); print(sh('logcat','-d','-s','PocketCoreArchive')[-5000:]); print(sh('logcat','-d','-b','crash')[-3000:])
open('logcat.txt','w').write(sh('logcat','-d','-t','4000')); open('debug.log','w').write(sh('shell',f"grep -av UpdateTip {D}/data/debug.log | tail -600"))
