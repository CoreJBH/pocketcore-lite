import subprocess,re,time,sys,os,xml.etree.ElementTree as ET
P='com.corejbh.pocketcorelite.test'; A='com.corejbh.pocketcorelite.place.ArchivePlaceActivity'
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
print(sh('root')); time.sleep(3); sh('wait-for-device'); print(sh('shell','getprop','ro.build.version.release'))
print(sh('install','-r',sys.argv[1]))
u=sh('shell','stat','-c','%u',f'/data/data/{P}')
sh('shell',f'''mkdir -p /data/data/{P}/shared_prefs; echo '<?xml version="1.0" encoding="utf-8"?><map><boolean name="screen_privacy" value="false" /></map>' > /data/data/{P}/shared_prefs/lite-settings.xml; chown -R {u}:{u} /data/data/{P}/shared_prefs; chmod 660 /data/data/{P}/shared_prefs/*; restorecon -R /data/data/{P}/shared_prefs''')
openapp(); t=state('first start'); expect(t,'NOT CHOSEN','nothing chosen')
# A phone folder
sh('shell','mkdir','-p','/sdcard/Bitcoin'); pick('Bitcoin')
t=state('phone folder','READY'); expect(t,'READY','phone folder in use'); expect(t,r'Phone storage / Bitcoin','named')
top(); tap('TEST'); t=state('phone folder test','came back equal'); expect(t,'blocks came back equal','blocks came back'); print(sh('shell','ls -lR /sdcard/Bitcoin'))
# restart
sh('shell','am','force-stop',P); openapp(); t=state('after restart','READY'); expect(t,'Phone storage / Bitcoin','remembered'); expect(t,'READY','ready after restart')
# Permission survives a reboot? simulated by force-stop only.
for i in range(5):
    sh('shell','mkdir','-p',f'/sdcard/Race{i}'); pick(f'Race{i}'); t=state(f'picked {i}','READY'); expect(t,f'Race{i}',f'picked again {i}')
# a virtual disk in place of a USB one
print(sh('shell','sm','set-virtual-disk','true')); time.sleep(4); d=sh('shell','sm','list-disks'); print(d)
if d: print(sh('shell','sm','partition',d.split()[0],'public')); time.sleep(8)
v=sh('shell','sm','list-volumes','public'); print(v); vol,_,uuid=v.split()[:3]
sh('shell','mkdir','-p',f'/mnt/media_rw/{uuid}/Archive'); print(sh('shell','ls','-la',f'/storage/{uuid}'))
# An app that has archived 1,000 blocks inside the app
sh('shell','am','force-stop',P); sh('push','device/seed.tgz','/data/local/tmp/seed.tgz')
u=sh('shell','stat','-c','%u',f'/data/data/{P}')
print(sh('shell',f'cd /data/data/{P}/files && rm -rf node && tar xzf /data/local/tmp/seed.tgz && chown -R {u}:{u} . && restorecon -R . ; ls -R places')); openapp()
t=state('seeded','READY'); expect(t,'^5, ','five archive files'); before=sh('shell',f'cd /data/data/{P}/files/places/*/ && sha256sum *')
pick('Archive','Virtual SD card.*'); t=state('ready to move','Move the archive|MOVE THE ARCHIVE'); expect(t,'MOVE THE ARCHIVE','move offered')
tap('COPY',scroll=True); t=state('moved','READY'); expect(t,'copied and checked','move finished')
after=sh('shell',f'cd /storage/{uuid}/Archive/*/ && sha256sum *'); print(before); print(after); (before==after) or fails.append('files differ')
tap('DELETE OLD COPY',scroll=True); tap('DELETE'); t=state('cleared','Freed'); expect(t,'Freed','old copy deleted'); print(sh('shell',f'ls -R /data/data/{P}/files/places'))
top(); tap('TEST'); t=state('disk test','came back equal'); expect(t,'blocks came back equal','blocks came back from the disk')
# unplug
print(sh('shell','sm','unmount',vol)); time.sleep(3); top(); tap('LOOK AGAIN'); t=state('unplugged'); expect(t,'NOT FOUND','unplugged disk is reported')
top(); tap('USE THIS PHONE',scroll=True); t=state('refuses another place'); expect(t,'cannot be read right now','does not abandon the archive')
print(sh('shell','sm','mount',vol)); time.sleep(5); top(); tap('LOOK AGAIN'); t=state('plugged in again','READY'); expect(t,'READY','works again')
# full
print(sh('shell',f'dd if=/dev/zero of=/mnt/media_rw/{uuid}/fill bs=1048576 2>&1 | tail -1; df /mnt/media_rw/{uuid}')); top(); tap('TEST'); t=state('full'); expect(t,'room','full disk is reported'); sh('shell','rm',f'/mnt/media_rw/{uuid}/fill')
# folder deleted
sh('shell',f'mv /mnt/media_rw/{uuid}/Archive /mnt/media_rw/{uuid}/Gone'); top(); tap('LOOK AGAIN'); t=state('folder gone'); expect(t,'NOT FOUND|FILES MISSING','missing folder is reported')
sh('shell',f'mv /mnt/media_rw/{uuid}/Gone /mnt/media_rw/{uuid}/Archive'); top(); tap('LOOK AGAIN'); t=state('folder back','READY'); expect(t,'READY','works again')
# permission withdrawn by Android
sh('shell','am','force-stop',P); print(sh('shell','am','force-stop','com.android.documentsui')); print(sh('shell','dumpsys activity permissions | grep -A3 -i archive | head'))
# Google Drive, on a phone without Google
openapp(); top(); tap('USE GOOGLE DRIVE',scroll=True); time.sleep(3); print('drive',texts()); shot('drive'); sh('shell','input','keyevent','4'); time.sleep(2)
openapp(); top()
for i in range(4): shot(f'page{i}'); sh('shell','input','swipe','500','1700','500','500','400'); time.sleep(1)
tap('A month',scroll=True); t=texts(); print('month',t); expect(t,'14 GB','month offered'); shot('month'); tap('10 GB'); t=texts(); expect(t,'A month does not fit','too small is said'); shot('month10')
# The way from SETTINGS
sh('shell','am','force-stop',P); sh('shell','am','start','-W','-n',f'{P}/com.corejbh.pocketcorelite.MainActivity'); time.sleep(6); tap('SETTINGS')
for i in range(14):
    if find('ARCHIVE LOCATION'): break
    sh('shell','input','swipe','500','1700','500','400','200'); time.sleep(.5)
shot('settings'); tap('ARCHIVE LOCATION'); time.sleep(2); t=state('from settings'); expect(t,'Where PocketCore Archive keeps','opens from SETTINGS')
print(sh('logcat','-d','-b','crash')[-3000:]); print('FAILS',fails); sys.exit(1 if fails else 0)
