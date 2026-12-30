import subprocess, re, time, sys, json, urllib.request, os
import xml.etree.ElementTree as ET
MODE=sys.argv[1]; SRV=sys.argv[2]; USER=sys.argv[3]; PW=sys.argv[4]; TV=len(sys.argv)>5 and sys.argv[5]=='tv'
OUT='smoke'; os.makedirs(OUT,exist_ok=True); n=[0]
def sh(*a,b=False):
    r=subprocess.run(['adb',*a],capture_output=True,timeout=90); return r.stdout if b else r.stdout.decode(errors='replace')
def dump():
    for _ in range(4):
        sh('shell','rm','-f','/sdcard/u.xml'); sh('shell','uiautomator','dump','/sdcard/u.xml'); t=sh('shell','cat','/sdcard/u.xml')
        if '<hierarchy' in t:
            out=[]
            for e in ET.fromstring(t[t.index('<'):]).iter('node'):
                x=[int(v) for v in re.findall(r'\d+',e.get('bounds'))]
                tx=e.get('text') or e.get('content-desc')
                if tx and x[2]>x[0] and x[3]>x[1]: out.append((tx,(x[0]+x[2])//2,(x[1]+x[3])//2,x))
            return out
        time.sleep(1)
    return []
def shot(name):
    n[0]+=1; open(f'{OUT}/{MODE}_{n[0]:02d}_{name}.png','wb').write(sh('exec-out','screencap','-p',b=True))
def find(t,exact=True,last=False):
    l=[d for d in dump() if (d[0]==t if exact else t.lower() in d[0].lower())]
    return (l[-1] if last else l[0]) if l else None
W,H=[int(v) for v in re.findall(r'(\d+)x(\d+)',sh('shell','wm','size'))[-1]]
def swipe(x1,y1,x2,y2,ms=350): sh('shell','input','swipe',*map(str,map(int,(x1,y1,x2,y2,ms)))); time.sleep(.7)
def tap(t,exact=True,last=False,scroll=0,wait=1.5):
    for i in range(scroll+1):
        d=find(t,exact,last)
        if d and (TV or d[2]<H*0.88 or scroll==0): sh('shell','input','tap',str(d[1]),str(d[2])); time.sleep(wait); return True
        if i<scroll: swipe(W*.75,H*.75,W*.75,H*.42)
    print('  !! NOT FOUND:',t,'| on screen:',[x[0] for x in dump()][:40]); return False
def typ(s): sh('shell','input','text',s.replace(' ','%s').replace('&','\\&')); time.sleep(.6)
def back(): sh('shell','input','keyevent','4'); time.sleep(1)
def key(*k):
    for x in k: sh('shell','input','keyevent',str(x)); time.sleep(.45)
def texts(): return [d[0] for d in dump()]
def api(path,method='GET',body=None):
    h={'Content-Type':'application/json','Authorization':'MediaBrowser Client="test", Device="test", DeviceId="test", Version="1"'+(f', Token="{TOK}"' if TOK else '')}
    r=urllib.request.Request(HOST+path,method=method,headers=h,data=None if body is None else json.dumps(body).encode())
    t=urllib.request.urlopen(r,timeout=30).read(); return json.loads(t) if t else None
HOST=SRV.replace('10.0.2.2','127.0.0.1'); TOK=None
TOK=api('/Users/AuthenticateByName','POST',{'Username':USER,'Pw':PW})['AccessToken']
def check(name,ok): print(('  PASS ' if ok else '  FAIL ')+name)
def alive():
    p=sh('shell','pidof','org.phoenicx.nova').strip()
    if not p: print('  !! APP DIED')
    return p
def section(t):
    if TV:
        for step in ('down','down','down','up','up','up','up'):
            d=[x for x in dump() if x[0]==t and x[1]<W*.28 and x[2]>H*.15]
            if d: sh('shell','input','tap',str(d[0][1]),str(d[0][2])); time.sleep(3); return
            if step=='down': swipe(W*.15,H*.85,W*.15,H*.4)
            else: swipe(W*.15,H*.4,W*.15,H*.85)
        print('  !! no section',t); return
    def chips():
        l=dump(); a=[x for x in l if x[0]=='Dashboard']; y=a[0][3][3] if a else H*.1
        return [x for x in l if y<x[2]<y+H*.075]
    for back_ in (0,1):
        for _ in range(9):
            c=chips(); d=[x for x in c if x[0]==t]
            if d and 20<d[0][1]<W-20: sh('shell','input','tap',str(d[0][1]),str(d[0][2])); time.sleep(3); return
            y=c[0][2] if c else H*.16
            if back_: swipe(W*.2,y,W*.85,y)
            else: swipe(W*.85,y,W*.25,y)
    print('  !! no chip',t,[x[0] for x in chips()])
def fill(label,val,clear=False):
    d=find(label.upper())
    if not d: print('  !! no field',label,texts()[:30]); return
    sh('shell','input','tap',str(d[1]+int(W*.05)),str(d[3][3]+int(H*(.035 if not TV else .06)))); time.sleep(1.5)
    if clear:
        key(123); [sh('shell','input','keyevent',*['67']*20) for _ in range(3)]
    typ(val); back()

PKG='org.phoenicx.nova'
def pos():
    t=sh('shell','dumpsys','media_session'); up=int(float(sh('shell','cat','/proc/uptime').split()[0])*1000)
    for b in t.split('package=')[1:]:
        if b.startswith(PKG):
            m=re.search(r'state=(\w+).*?position=(-?\d+).*?updated=(\d+)',b.replace('PlaybackState {',''))
            m2=re.search(r'state=PlaybackState \{state=(\w+)(?:\(\d+\))?, position=(-?\d+).*?speed=([\d.]+), updated=(\d+)',b)
            if m2:
                st,p,sp,u=m2.group(1),int(m2.group(2)),float(m2.group(3)),int(m2.group(4))
                return (p+(up-u if (st in('3','PLAYING')) else 0))/1000
    return None
def ud(i): 
    u=api(f'/Users/{UID}/Items/{i}')['UserData']; return u['PlaybackPositionTicks']/1e7,u['Played']
def seed(i,sec,played=False): api(f'/UserItems/{i}/UserData?userId={UID}','POST',{'PlaybackPositionTicks':int(sec*1e7),'Played':played})
def net(on):
    for x in ('wifi','data'): sh('shell','svc',x,'enable' if on else 'disable')
    time.sleep(12 if on else 3)
def play(i):
    sh('shell','am','start','-f','0x34000000','-n',PKG+'/.MainActivity','--es',KEY,i,'--el','wn_play_ticks',str(int(ud(i)[0]*1e7)))
    for _ in range(40):
        time.sleep(1); p=pos()
        if p and p>0.5: return p
    print('   not playing', texts()[:15]); shot('noplay'); return None
def openapp(): sh('shell','am','start','-n',PKG+'/.MainActivity'); time.sleep(14)
def stop(): sh('shell','am','force-stop',PKG); time.sleep(1)
def leave():
    for _ in range(3):
        if pos() is None: return
        back(); time.sleep(1)
UID=[u for u in api('/Users') if u['Name']==USER][0]['Id']
KEY='wn_play_id'
items={x['Name']:x for x in api(f'/Users/{UID}/Items?Recursive=true&IncludeItemTypes=Movie&Fields=Path')['Items']}
print({k:(v.get('RunTimeTicks'),v['Path']) for k,v in items.items()})
def scenario(*a):
    try: scenario_(*a)
    except Exception as e: print('  ERR',a[:2],a[3],repr(e)[:200])
def scenario_(ver,kind,i,name,start,act,secs=14):
    stop(); time.sleep(65); print('   length known to server:',api(f'/Users/{UID}/Items/{i}').get('RunTimeTicks')); seed(i,start)
    p0=play(i)
    if p0 is None: print(f'  FAIL [{ver}] {kind}: {name}: did not play'); return
    time.sleep(secs); want=[pos()]
    act(want); time.sleep(6)
    got,played=ud(i); w=want[0]
    ok=(w is not None and abs(got-w)<=8 and not played)
    print(f"  {'PASS' if ok else 'FAIL'} [{ver}] {kind}: {name}: started at {p0:.0f}s, left at {w and round(w)}s, server has {got:.0f}s played={played}")
    stop(); q=play(i); good=q is not None and w is not None and abs(q-w)<=10
    print(f"      {'PASS' if good else 'FAIL'} plays on from {q and round(q)}s"); leave(); time.sleep(2)
def a_back(w): w[0]=pos(); leave()
def a_home(w): w[0]=pos(); key(3); time.sleep(3); (w.__setitem__(0,pos() or w[0])); stop(); openapp()
def a_kill(w): w[0]=pos(); stop(); openapp()
def a_offline(w): net(False); time.sleep(3); w[0]=pos(); leave(); time.sleep(2); stop(); net(True); openapp()

def playing():
    t=sh('shell','dumpsys','media_session')
    for b in t.split('package=')[1:]:
        if b.startswith(PKG):
            m=re.search(r'state=PlaybackState \{state=(\w+)',b); return bool(m and m.group(1) in ('3','PLAYING'))
    return False
def top(): return [l.strip()[-90:] for l in sh('shell','dumpsys','activity','activities').splitlines() if 'ResumedActivity' in l][:1]
def docker(x): subprocess.run(['docker',x,'jf'],capture_output=True)
def ok(c,t): print(('  PASS ' if c else '  FAIL ')+t)
def front(): sh('shell','am','start','-a','android.intent.action.MAIN','-c','android.intent.category.LAUNCHER','-f','0x10200000','-n',PKG+'/.MainActivity')
def calm():
    for _ in range(4):
        x=texts()
        if any("responding" in y for y in x): tap('Wait'); time.sleep(3)
        else: return
calm(); sh('shell','settings','put','global','hide_error_dialogs','1')

def focused():
    sh('shell','rm','-f','/sdcard/u.xml'); sh('shell','uiautomator','dump','/sdcard/u.xml'); t=sh('shell','cat','/sdcard/u.xml')
    try: root=ET.fromstring(t[t.index('<'):])
    except Exception: return None
    for e in root.iter('node'):
        if e.get('focused')=='true':
            return [x.get('text') for x in e.iter('node') if x.get('text')]

from collections import Counter
OLDSRV='http://10.0.2.2:8098'; NEWSRV='http://10.0.2.2:8097'
def log(tag):
    """What the app asked the server since the last look"""
    f={'new':'/tmp/px/new.log','old':'/tmp/px/old.log'}[tag]
    t=open(f,errors='replace').read(); a=t[seen.get(tag,0):]; seen[tag]=len(t); return a
seen={}
LEGACY=re.compile(r'"(GET|POST|DELETE) /Users/[0-9a-f-]{32,36}/(Items|Views|FavoriteItems|PlayedItems|Images|Password)|"POST /Users/[0-9a-f-]{32,36} ')
def norm(p): return re.sub(r'[0-9a-f]{8}-?[0-9a-f]{4}-?[0-9a-f]{4}-?[0-9a-f]{4}-?[0-9a-f]{12}','{id}',p.split('?')[0])
def traffic(tag,title):
    c=Counter(); bad=[]; leg=0
    for l in log(tag).splitlines():
        m=re.match(r'"(\w+) (\S+) [^"]*" (\d+) \| (.*)',l)
        if not m: continue
        me,p,st,b=m.groups(); c[(me,norm(p),st)]+=1
        if LEGACY.search(l): leg+=1
        if st[0] in '45': bad.append(f'{me} {re.sub("(ApiKey|api_key)=[0-9a-f]+","",p)} {st} {b[:200]}')
    print(f'--- traffic {title}: {sum(c.values())} requests, {len(c)} different, old addresses {leg}, refused {len(bad)}')
    for (me,p,st),k in sorted(c.items(),key=lambda x:x[0][1]): print(f'      {st} {me} {p} x{k}')
    for b in bad: print('      REFUSED',b)
    return c,leg,bad
def setapp(ver,apk):
    print('=====',ver); sh('uninstall',PKG); print(sh('install',apk).strip()); sh('shell','pm','grant',PKG,'android.permission.POST_NOTIFICATIONS'); sh('logcat','-c')
def signin(srv,pw=PW):
    openapp(); calm(); fill('Server',srv,True); fill('Username',USER); fill('Password',pw); tap('Sign In'); time.sleep(10)
def login(pw,user=USER):
    try: return bool(api_as(None,'/Users/AuthenticateByName','POST',{'Username':user,'Pw':pw}))
    except Exception: return False
def api_as(tok,path,method='GET',body=None,dev='t2'):
    h={'Content-Type':'application/json','Authorization':f'MediaBrowser Client="test", Device="{dev}", DeviceId="{dev}", Version="1"'+(f', Token="{tok}"' if tok else '')}
    t=urllib.request.urlopen(urllib.request.Request(HOST+path,method=method,headers=h,data=None if body is None else json.dumps(body).encode()),timeout=30).read(); return json.loads(t) if t else None
def iconrow():
    """The phone's icon buttons beside Play: clickable things without text, left to right"""
    t=sh('shell','rm -f /sdcard/u.xml; uiautomator dump /sdcard/u.xml >/dev/null; cat /sdcard/u.xml'); root=ET.fromstring(t[t.index('<'):]); r=[]
    p=[x for x in dump() if x[0] in('Play','Resume')][0]
    for e in root.iter('node'):
        x=[int(v) for v in re.findall(r'\d+',e.get('bounds'))]
        if e.get('clickable')=='true' and abs((x[1]+x[3])//2-p[2])<60 and x[0]>p[1]: r.append(((x[0]+x[2])//2,(x[1]+x[3])//2))
    return sorted(r)
def T(f):
    try: f()
    except Exception as e:
        import traceback; print('  ERR',getattr(f,'__name__','?'),repr(e)[:200]); traceback.print_exc(); shot('err_'+f.__name__)
def press(x,y): sh('shell','input','tap',str(x),str(y)); time.sleep(2)
def dash():
    stop(); openapp(); tap('Profile'); time.sleep(3); tap('Dashboard',scroll=3); time.sleep(6)
def openfilm(t='Local Film',lib='Movies'):
    stop(); openapp(); tap('Library'); time.sleep(4); g=[x for x in dump() if x[0]==lib]; press(g[0][1],g[0][2]-(0 if len(g)>1 else 160)); time.sleep(7); tap(t); time.sleep(5)

def browse(srvname):
    def go():
        openapp(); x=texts(); ok(any('Film' in y for y in x),f'{srvname}: home shows titles {x[:14]}'); shot(srvname+'_home')
        for _ in range(3): swipe(W*.5,H*.8,W*.5,H*.3)
        shot(srvname+'_home2'); 
        openfilm(); shot(srvname+'_film'); r=iconrow(); print('   icons',r); L=items['Local Film']['Id']
        press(*r[-1]); u=oapi(f'/Items?userId={OUID}&Ids='+OI['Local Film'])['Items'][0]['UserData']; ok(u['IsFavorite'],f'{srvname}: favourite reaches the server')
        press(*r[-1]); u=oapi(f'/Items?userId={OUID}&Ids='+OI['Local Film'])['Items'][0]['UserData']; ok(not u['IsFavorite'],f'{srvname}: favourite removed again')
        press(*iconrow()[-2]); time.sleep(3); u=oapi(f'/Items?userId={OUID}&Ids='+OI['Local Film'])['Items'][0]['UserData']; ok(u['Played'],f'{srvname}: watched reaches the server')
        press(*iconrow()[-2]); time.sleep(3); u=oapi(f'/Items?userId={OUID}&Ids='+OI['Local Film'])['Items'][0]['UserData']; ok(not u['Played'],f'{srvname}: watched removed again')
        openfilm('One Man Army','Shows'); time.sleep(3); x=texts(); ok(any('Season' in y or 'S1' in y for y in x),f'{srvname}: a show opens with its episodes {x[:14]}'); shot(srvname+'_show')
        stop(); openapp(); tap('Search'); time.sleep(3); d=find('Search',False); typ('Local'); time.sleep(5); x=texts(); ok(any('Local Film'==y for y in x),f'{srvname}: search {x[:10]}'); shot(srvname+'_search')
        # play: place kept and taken up again
        openfilm(); tap('Play'); time.sleep(32); p=pos(); shot(srvname+'_play'); leave(); time.sleep(5)
        u=oapi(f'/Items?userId={OUID}&Ids='+OI['Local Film'])['Items'][0]['UserData']; g=u['PlaybackPositionTicks']/1e7; ok(p is not None and abs(g-p)<8,f'{srvname}: played to {p and round(p)}s, server has {g:.0f}s')
        stop(); openapp(); ok(any('Local Film'==y for y in texts()),f'{srvname}: on home for continuing'); shot(srvname+'_resume')
    go.__name__='browse_'+srvname; return go

TOKO=None
def oapi(path,method='GET',body=None):
    h={'Content-Type':'application/json','Authorization':'MediaBrowser Client="t", Device="to", DeviceId="to", Version="1"'+(f', Token="{TOKO}"' if TOKO else '')}
    t=urllib.request.urlopen(urllib.request.Request(OH+path,method=method,headers=h,data=None if body is None else json.dumps(body).encode()),timeout=30).read(); return json.loads(t) if t else None
def against(h):
    global OH,TOKO,OUID,OI
    OH=h; TOKO=None; r=oapi('/Users/AuthenticateByName','POST',{'Username':USER,'Pw':PW}); TOKO=r['AccessToken']; OUID=r['User']['Id']
    OI={x['Name']:x['Id'] for x in oapi(f'/Users/{OUID}/Items?Recursive=true&IncludeItemTypes=Movie,Series')['Items']}; print('server',oapi('/System/Info/Public')['Version'],list(OI))

def users():
    dash(); section('Users'); tap('Add user',scroll=1) or tap('Add a user'); time.sleep(2); fill('Name','bob'); fill('Password (optional)','old1'); shot('adduser'); tap('Add'); time.sleep(4)
    ok('bob' in [u['Name'] for u in api('/Users')] and login('old1','bob'),'user added, signs in with that password')
    tap('bob'); time.sleep(4); shot('bob'); fill('Name','bobby',True); tap('Rename'); time.sleep(4); ok('bobby' in [u['Name'] for u in api('/Users')],'rename reaches the server')
    fill('New password','new22'); tap('Set password'); time.sleep(4); print('  ',[x for x in texts() if 'assword' in x]); ok(login('new22','bobby') and not login('old1','bobby'),"another person's password changed"); shot('bobpass')
    tap('Remove password'); time.sleep(2); tap('Remove'); time.sleep(4); ok(login('','bobby'),'password removed')
def rights():
    dash(); section('Users'); tap('bobby',scroll=2); time.sleep(3)
    tap('Download',scroll=4); time.sleep(1); tap('Save changes',scroll=12) or tap('Save',scroll=2); time.sleep(4); shot('rights'); p=[u for u in api('/Users') if u['Name']=='bobby'][0]['Policy']; ok(p['EnableContentDownloading']==False,'rights reach the server')
def ownpass():
    global TOK
    dash(); section('Users'); d=[x for x in dump() if x[0]==USER and x[2]>H*.2]; press(d[-1][1],d[-1][2]); time.sleep(3); shot('own')
    fill('Your current password','wrong'); fill('New password','fresh1'); tap('Set password'); time.sleep(4); x=texts(); print('  ',x[:30]); ok(not login('fresh1') and login(PW),'wrong current password: refused'); ok(any('Invalid user' in y for y in x),'and says so'); shot('own_wrong')
    fill('Your current password',PW,True); fill('New password','fresh1',True); tap('Set password'); time.sleep(4); ok(login('fresh1'),'own password changed'); shot('own_done')
    fill('Your current password','fresh1',True); fill('New password',PW,True); tap('Set password'); time.sleep(4); ok(login(PW),'and changed back'); TOK=api_as(None,'/Users/AuthenticateByName','POST',{'Username':USER,'Pw':PW},'test')['AccessToken']; ok(any('Set password'==y for y in texts()),'still signed in')
def picture():
    b=open('ci/face.png','rb').read(); import base64
    r=urllib.request.Request(HOST+f'/UserImage?userId={UID}',method='POST',headers={'Content-Type':'image/png','Authorization':f'MediaBrowser Client="t", Device="t", DeviceId="t", Version="1", Token="{TOK}"'},data=base64.b64encode(b)); urllib.request.urlopen(r)
    dash(); section('Users'); time.sleep(3); shot('avatars'); l=open('/tmp/px/new.log').read(); ok(bool(re.search(r'GET /UserImage[^"]*" 200',l)),'profile picture comes from the new address')
def server():
    a=api('/System/Configuration'); dash(); section('Overview')
    section('Server')
    tap('Group movies into collections',scroll=8); time.sleep(1); shot('group'); 
    if not tap('Save changes',scroll=6): print(texts())
    time.sleep(4); b=api('/System/Configuration'); d={k:(a[k],b[k]) for k in b if a.get(k)!=b[k]}; ok(set(d)=={'EnableGroupingMoviesIntoCollections'},f'collections setting saved, nothing else changed: {d}')
def playback():
    a=api('/System/Configuration/encoding'); dash(); section('Playback'); x=texts(); print('  ',x); shot('playback'); tap('Very fast',scroll=14); time.sleep(1); shot('preset'); tap('Save changes',scroll=6); time.sleep(4); b=api('/System/Configuration/encoding'); d={k:(a.get(k),b[k]) for k in b if a.get(k)!=b[k]}; ok(set(d)=={'EncoderPreset'},f'transcoding setting: {d}')
def allsections():
    dash()
    for t in ('Overview','Users','Libraries','Playback','Devices','Activity','Scheduled tasks','Plugins','Networking','API keys','Logs','Backups'):
        section(t); time.sleep(2); x=texts(); bad=[y for y in x if re.search(r"couldn|error|doesn't have|only server admins",y,re.I)]; ok(not bad and bool(alive()),f'section {t} opens {bad}'); shot('sec_'+t.replace(' ','_'))
def together():
    tk=api_as(None,'/Users/AuthenticateByName','POST',{'Username':'zed','Pw':'zed1'},'zed')['AccessToken']
    import threading
    L=items['Local Film']['Id']; seed(L,0)
    stop(); openapp(); openfilm(); r=iconrow(); press(*r[0]); time.sleep(3); x=texts(); print('  ',x[-15:]); shot('sync_menu')
    for t in ('Start a watch party','New group','Watch with everyone','Create group'):
        if find(t,False): tap(t,False); break
    time.sleep(12); shot('sync_started'); g=api_as(tk,'/SyncPlay/List',dev='zed'); print('  groups',g); ok(bool(g) and USER in g[0]['Participants'],'group made; the app is in it')
    print('   playing',playing(),pos()); 
    if not g: return
    gid=g[0]['GroupId']; api_as(tk,'/SyncPlay/SetIgnoreWait','POST',{'IgnoreWait':True},'zed') if False else None
    print('   second person joins'); api_as(tk,'/SyncPlay/Join','POST',{'GroupId':gid},'zed'); time.sleep(2); api_as(tk,'/SyncPlay/SetIgnoreWait','POST',{'IgnoreWait':True},'zed'); time.sleep(4)
    g=api_as(tk,'/SyncPlay/List',dev='zed'); print('  ',g); ok(len(g[0]['Participants'])==2,'two in the group')
    ok(playing(),'film plays in the group'); p=pos(); api_as(tk,'/SyncPlay/Pause','POST',{},'zed'); time.sleep(4); ok(not playing(),'pause by the other person pauses the app')
    api_as(tk,'/SyncPlay/Unpause','POST',{},'zed'); time.sleep(6); ok(playing(),'play by the other person plays it'); api_as(tk,'/SyncPlay/Seek','POST',{'PositionTicks':int(300*1e7)},'zed'); time.sleep(12); p=pos(); ok(p is not None and 295<p<325,f'jump by the other person: now at {p}'); shot('sync_seek')
    api_as(tk,'/SyncPlay/Leave','POST',{},'zed')
def quick():
    r=urllib.request.Request(HOST+'/QuickConnect/Initiate',method='POST',headers={'Authorization':'MediaBrowser Client="tv", Device="tv", DeviceId="qc1", Version="1"'}); q=json.loads(urllib.request.urlopen(r).read())
    dash(); tap('Sign in a device (Quick Connect)',scroll=5); time.sleep(3); d=find('CODE') or find('Code',False); press(d[1]+int(W*.05),d[3][3]+int(H*.035)); typ(q['Code']); tap('Sign in'); time.sleep(4)
    r=urllib.request.Request(HOST+'/QuickConnect/Connect?Secret='+q['Secret'],headers={'Authorization':'MediaBrowser Client="tv", Device="tv", DeviceId="qc1", Version="1"'}); ok(json.loads(urllib.request.urlopen(r).read())['Authenticated'],'Quick Connect')
def tracks():
    two=[k for k in items if k.startswith('Two')]; print('  ',two); i=items[two[0]]['Id']; stop(); play(i); time.sleep(12)
    press(W//2,H//2); print('  ',texts()); shot('tracks')
    for t in ('Audio','Sound','Audio & subtitles','Subtitles'):
        if find(t): tap(t); break
    time.sleep(2); x=texts(); print('  ',x); shot('tracks2'); d=find('German',False) or find('Deutsch',False)
    if d: press(d[1],d[2]); time.sleep(14); k=api(f'/Items/{i}?userId={UID}')['MediaSources'][0]; print('   server default audio now',k.get('DefaultAudioStreamIndex')); ok(k.get('DefaultAudioStreamIndex')==2,'the sound you choose is remembered by the server')
    leave()




APK='app/build/outputs/apk/release/app-release.apk'
PAT={'en':r'^English line (\d+)$','de':r'^Deutsche Zeile (\d+)','ml':r'^മലയാളം വരി (\d+)$','ta':r'^Tamil line (\d+)$'}
def subs():
    """What's shown: language -> (number, box)"""
    r={}
    for x in dump():
        for k,p in PAT.items():
            m=re.match(p,x[0])
            if m: r[k]=(int(m.group(1)),x[3])
    return r
def pause(): key(127); time.sleep(2)
def resume(): key(126); time.sleep(1)
def foc():
    f=focused(); return f if isinstance(f,list) else [f]
def go(label,n=25):
    """Remote: down (then up) to the row with this text"""
    for k in [20]*n+[19]*n:
        f=[x for x in (foc() or []) if x]
        if f and str(f[0]).startswith(label): return True
        key(k)
    print('  !! remote cannot reach',label,texts()[:40]); return False
def pick(label,last=False):
    if TV:
        if label=='Appearance': r=go('Second subtitle'); key(22)
        else: r=go(label)
        key(23); time.sleep(2.5); return r
    for _ in range(4):
        g=[x for x in dump() if x[0]==label or x[0].startswith(label)]
        if g: g=g[-1] if last else g[0]; sh('shell','input','tap',str(g[1]),str(g[2])); time.sleep(2.5); return True
        mx=max([x[3][2] for x in dump()] or [2000]); swipe(mx-250,850,mx-250,450,500)
    print('  !! NOT FOUND',label,texts()[-22:]); return False
def panel():
    pause(); key(82); time.sleep(1.5); pick('Subtitles')
def same(a,b,t):
    key(4); time.sleep(1.2)
    s=subs(); print('  ',{k:v for k,v in s.items()},pos())
    p=pos(); good=a in s and b in s and s[a][0]==s[b][0] and p is not None and abs(s[a][0]-p/4)<1.3
    ok(good,t); return s
def film(t): return items[t]['Id']

PAT['fr']=r'^Ligne francaise (\d+)$'
def film(t): return FILMS[t]
def first(lang):
    panel(); pick(lang,True); time.sleep(3)
def second(lang):
    panel(); pick('Second subtitle'); x=texts(); print('  ',x); r=pick(lang,True); time.sleep(3); return x
def both(a,b,t,wait=9):
    resume(); time.sleep(wait); pause(); s=same(a,b,t); shot(re.sub('[^A-Za-z0-9]','_',t)[:30]); return s
def start(t):
    leave(); stop(); r=play(film(t)); time.sleep(12); return r
def pictures():
    start('Zpicq'); first('German'); x=second('Tamil'); ok(any('they are pictures' in y for y in x) or TV,'picture subtitles: the notice'); ok(sum("Can't be added" in y for y in x)==2,'both picture ones listed as not possible')
    both('de','ta','film with pictures and text: two text ones'); panel(); pick('Second subtitle'); shot('notice')
    if TV: ok(go('Some subtitles of this video'),'remote reaches the notice'); shot('notice_focus'); key(23)
    else:
        for _ in range(3): 
            if find('To add another one',False): break
            swipe(1900,900,1900,500) if W<H else swipe(W*.85,H*.8,W*.85,H*.4)
        shot('notice2'); tap('To add another one',exact=False)
    time.sleep(2); x=texts(); ok('Find subtitles' in x,'the notice opens the online search'); shot('search'); key(4); time.sleep(1); key(4); time.sleep(1)
    first('English'); time.sleep(3); resume(); time.sleep(6); pause(); key(4); time.sleep(1); shot('pgs_first'); s=subs(); print('  ',s); ok(set(s)=={'ta'} and s['ta'][1][1]<150,'picture first: the text one is at the top')
def onlypictures():
    start('Zonlyq'); first('English'); panel(); pick('Second subtitle'); x=texts(); print('  ',x); shot('only_pictures'); ok(any('they are pictures' in y for y in x),'only pictures: the notice'); key(4)
def online():
    start('Zoneq'); first('German'); panel(); pick('Second subtitle'); x=texts(); ok(any('no other subtitle' in y for y in x),'nothing else: the notice')
    if TV: go('This video has no other'); key(23)
    else: tap('To add another one',exact=False)
    time.sleep(2); pick('French'); time.sleep(4); pick('Mock.Film.French'); time.sleep(32); print('  ',texts()[:20]); s=both('de','fr','found online: added as the second, the first stays')
    panel(); print('   panel',texts()); shot('online_panel'); key(4); print('   server',[(s['Index'],s.get('Language'),s.get('IsExternal'),s.get('Codec')) for s in api(f"/Items/{film('Zoneq')}?userId={UID}")['MediaStreams']])
    print(subprocess.run("timeout 40 adb logcat -d | grep -iE 'ExoPlayer|Subtitle|Webvtt' | tail -30; grep -E 'Subtitles/|PlaybackInfo' /tmp/px/new.log | tail -6 | cut -c1-300",shell=True,capture_output=True).stdout.decode())
    leave(); start('Zoneq'); pause(); same('de','fr','opened again after that')
    # The usual search, for the first subtitle
    start('Zmpq'); first('English'); panel(); pick('Find subtitles online'); pick('French'); time.sleep(4); pick('Mock.Film.French'); time.sleep(32); resume(); time.sleep(8); pause(); key(4); time.sleep(1); s=subs(); print('  ',s); ok('fr' in s and 'en' not in s,'online search for the first one: the found one is shown'); shot('first_online')
def mp4():
    start('Zmpq'); first('German'); second('English'); both('de','en','MP4 file')
def sames():
    start('Zsameq'); first('Tamil'); panel(); pick('Second subtitle'); x=texts(); print('  ',x); l=[y for y in x if y.startswith('German')]; pick(l[-1] if l else 'German'); time.sleep(3); s=both('ta','de','one language twice: the very one picked'); start('Zsameq'); pause(); s=subs(); print('  ',s); ok('ta' in s and len(s)==2,'opened again: two shown')
def episodes():
    E=EPS; leave(); stop(); play(E[0]); time.sleep(12); first('German'); second('Tamil'); both('de','ta','episode 1'); key(87); time.sleep(16); pause(); x=texts(); s=same('de','ta','next episode: both go on'); key(87); time.sleep(16); pause(); same('de','ta','and the one after')
def transcode():
    leave(); stop(); openapp()
    if TV: 
        print('   (phone only)'); return
    tap('Profile'); time.sleep(3); tap('Direct play only',scroll=6); time.sleep(1); print('  ',[x for x in texts() if x in('On','Off')])
    start('Zoddq'); time.sleep(15); x=panel(); x=texts(); print('  ',x); key(4); first('German'); second('English'); both('de','en','converted by the server',12); print('   transcoding:',[s.get('PlayState',{}).get('PlayMethod') for s in api('/Sessions') if s.get('NowPlayingItem')])
    leave(); stop(); openapp(); tap('Profile'); time.sleep(3); tap('Direct play only',scroll=6)
def remotepic():
    start('Zremq'); first('German'); x=second('Tamil'); ok(sum("Can't be added" in y for y in x)>=1,'remote film: picture ones known'); both('de','ta','remote film with pictures')
def offline():
    if TV: return
    leave(); stop(); openfilm('Zmpq'); r=iconrow(); print('   icons',r); press(*r[-3]); time.sleep(3); x=texts(); print('  ',x[-25:]); shot('download')
    for t in ('Download','Start download','Download now'):
        if find(t): tap(t,last=True); break
    time.sleep(30); stop(); net(False); openapp(); shot('off1'); x=texts(); print('  ',x[:20])
    if find('Watch downloads'): tap('Watch downloads')
    else: tap('Profile'); time.sleep(2); tap('Downloads')
    time.sleep(4); print('  ',texts()); shot('off2'); tap('Zmpq',last=True); time.sleep(12)
    if pos() is None: tap('Play',exact=False); time.sleep(10)
    first('German'); second('English'); both('de','en','downloaded film, no internet'); panel(); pick('Second subtitle'); print('  ',texts()); shot('off_list'); leave(); net(True)
def tags():
    if TV: return
    for t,w in (('KillR',['1080p','WEB-DL','H.264','Hindi','Malayalam','Kannada']),('Ztallq',['4K','BluRay','HEVC','10-bit','Atmos','Tamil','Telugu'])):
        openfilm(t); x=texts(); print('  ',x[:30]); ok(all(z in x for z in w),f'{t}: tags from the name {[z for z in w if z not in x]}'); shot('tags_'+t)
def seen_tags():
    x=texts(); i=x.index('2024'); return x[i:i+14]
def played():
    if TV: stop(); return
    openfilm('Ztagq (2024)'); a=seen_tags(); print('  ',a); ok(all(t in a for t in('720p','WEB-DL','HEVC','Hindi','Malayalam')),'before playing: tags from the name'); shot('before')
    tap('Play'); time.sleep(25); print('   at',pos()); leave(); time.sleep(8); b=seen_tags(); print('  ',b); ok(all(t in b for t in('HD','5.1','Tamil','English')) and not any(t in b for t in('720p','WEB-DL','HEVC','Hindi','Malayalam')),'back from playing: tags from the file itself'); shot('after')
    openfilm('Ztagq (2024)'); c=seen_tags(); ok(c[:8]==b[:8],f'the same when opened again {c}')
def edge(right=False):
    y=str(int(ch()*.55)); a,b=(cw()-3,int(cw()*.6)) if right else (3,int(cw()*.4)); sh('shell','input','swipe',str(a),y,str(b),y,'160'); time.sleep(2.5)
def inplayer(): return 'PlayerActivity' in ' '.join(top())
def film0(controls):
    stop(); openapp(); play(film('Ztallq')); time.sleep(11)
    if controls: sh('shell','input','tap',str(cw()//2),str(int(ch()*.35))); time.sleep(1.2)
def swipes(new):
    if TV: return
    print('   mode',sh('shell','settings','get','secure','navigation_mode').strip())
    for right in (False,True):
        film0(False); print('   player',inplayer(),'landscape',land()); edge(right); g=not inplayer(); n=1
        while inplayer() and n<5: edge(right); n+=1
        ok(g,f'film only, back swipe from the {"right" if right else "left"}: left after {n if not inplayer() else "never"}')
        film0(True); edge(right); g=not inplayer(); ok(g,'with the buttons on: back swipe leaves at once'); 
    if not new: return
    film0(True); tap('Subtitles'); time.sleep(1.5); edge(); ok(inplayer() and 'Find subtitles online' not in texts(),'menu open: back closes only the menu')
    film0(False); home(); ok(not inplayer() and playing(),f'film only: one swipe up, small window {top()}')
    film0(True); tap('Lock screen'); time.sleep(5); edge(); edge(); ok(inplayer(),'locked: stays'); 
    film0(False); swipe(cw()//2,2,cw()//2,ch()*.5,200); time.sleep(1); shot('clock_down'); time.sleep(5); shot('clock_gone')
    w=sh('shell','dumpsys','window','windows'); i=w.find('StatusBar}'); print('   clock row visible',[l.strip() for l in w[i:i+5000].split('\n') if 'isVisible' in l][:1])
def oldswipes(): setapp('OLD 2.5.8','old.apk'); signin(NEWSRV); openapp(); swipes(False)
def newswipes(): setapp('NEW',APK); signin(NEWSRV); openapp(); swipes(True)
def sounds():
    """Sounds being mixed right now, for the whole device"""
    t=sh('shell','dumpsys','media.audio_flinger'); return sum([[1]*int(n) for n in re.findall(r'of which (\d+) are active',t)],[])
def menu(*names):
    key(82); time.sleep(1.3)
    for n in names: pick(n)
def shown(): return [x for x in texts() if x in ('Quick options','Subtitles','Audio','Playback speed','Second subtitle','Subtitle look','Find subtitles','French subtitles')]
def backs(new):
    start('Ztwoq'); resume()
    for path,title in ((('Subtitles',),'Off'),(('Audio',),'Malayalam'),(('Speed',),'Playback speed'),((),'Quick options')):
        key(4); time.sleep(1); 
        if not inplayer(): start('Ztwoq')
        pause(); menu(*path); x=texts(); there=title in x; key(4); time.sleep(1.5); y=texts(); ok(there and title not in y and inplayer(),f'Back closes {path or "quick options"} (was open {there}, still open {title in y}, in player {inplayer()})')
        if title in y: stop(); start('Ztwoq')
    if not new: return
    pause(); menu('Subtitles'); x=texts(); print('  ',x); ok('Second subtitle' in x and 'Appearance' in x,'second subtitle offered although subtitles are off'); shot('subs_off'); pick('Second subtitle'); x=texts(); ok('Choose the first subtitle' in x,'says to choose the first one'); shot('choose_first'); pick('Choose the first subtitle'); pick('German'); time.sleep(2)
    for path,title in ((('Subtitles','Second subtitle'),'Shown together with the first one'),(('Subtitles','Appearance'),'For every video on this device')):
        menu(*path); there=title in texts(); key(4); time.sleep(1.5); ok(there and title not in texts() and inplayer(),f'Back closes {path[-1]}')
    menu('Subtitles','Second subtitle'); pick('English'); time.sleep(2); both('de','en','two subtitles on this TV'); 
    menu('Subtitles','Find subtitles online'); time.sleep(1); pick('French'); time.sleep(4); a='French subtitles' in texts(); key(4); time.sleep(1.5); b='Find subtitles' in texts(); key(4); time.sleep(1.5); ok(a and b and 'Find subtitles' not in texts() and inplayer(),f'online search: Back to the languages, then out {a} {b}')
    menu('Subtitles','Appearance','Move and resize the first'); key(4); time.sleep(1); ok(not any('Done' in x for x in texts()) and inplayer(),'Back ends moving')
    pause(); key(4); time.sleep(1); ok(inplayer(),'Back first hides the buttons'); key(4); time.sleep(2.5); ok(not inplayer(),'then leaves the film')
def audio(new):
    start('Ztwoq'); resume(); time.sleep(3); print('   tracks',[(s.get('Language'),s.get('Codec')) for s in api(f"/Items/{film('Ztwoq')}?userId={UID}")['MediaStreams'] if s['Type']=='Audio'])
    s=sounds(); print('  ',s); ok(len(s)==1,'one sound at the start')
    for l in ('Tamil','Hindi','English','Malayalam','Tamil','Malayalam'):
        menu('Audio',l); time.sleep(1); resume(); time.sleep(5); s=sounds(); print('  ',s); ok(len(s)==1 and playing(),f'sound changed to {l}: one sound'); 
    menu('Audio'); shot('audio_menu'); key(4)
    menu('Audio','Tamil'); time.sleep(1); play(film('Zmpq')); time.sleep(8); resume(); time.sleep(3); s=sounds(); ok(len(s)==1,f'another film opened from the TV home while one plays: one sound {len(s)}'); leave(); time.sleep(4); ok(not sounds(),'after leaving: silence')
    openapp(); openfilm('Ztwoq'); d=[x for x in dump() if x[0] in('Resume','Play')][0]; subprocess.run(['adb','shell',f'input tap {d[1]} {d[2]}; input tap {d[1]} {d[2]}']); time.sleep(14); s=sounds(); ok(len(s)==1,f'Play pressed twice quickly: one sound {len(s)}'); key(4,4); time.sleep(3); key(4); time.sleep(3); print('   after back',top(),len(sounds()))
    if not TV: key(3); time.sleep(2)
def box():
    if not TV: return
    dash(); tap('Sign in a device (Quick Connect)',scroll=5); time.sleep(3); a='CODE' in texts(); key(4); time.sleep(1.5); ok(a and 'CODE' not in texts() and 'Dashboard' in ' '.join(texts()),f'Dashboard box: Back closes it {a}')
def rewind(): key(88); time.sleep(1); pause()
def subs2():
    start('Ztwoq'); rewind(); menu('Subtitles','Off'); menu('Subtitles'); x=texts(); print('  ',x[-14:]); ok('Second subtitle' in x and 'Appearance' in x,'subtitles off: second subtitle still offered'); shot('subs_off'); pick('Second subtitle'); x=texts(); ok('Choose the first subtitle' in x,'says to choose the first one'); shot('choose_first'); pick('Choose the first subtitle'); ok('Subtitles' in texts(),'and leads there'); pick('German'); time.sleep(2)
    menu('Subtitles','Second subtitle'); pick('English'); time.sleep(2); rewind(); resume(); time.sleep(7); pause(); 
    if TV: key(4); time.sleep(1.2)
    s=subs(); print('  ',s); ok('de' in s and 'en' in s and s['de'][0]==s['en'][0],'two subtitles together'); shot('two')
    for path,title in ((('Subtitles','Second subtitle'),'Shown together with the first one'),(('Subtitles','Appearance'),'For every video on this device')):
        menu(*path); there=title in texts(); key(4); time.sleep(1.5); ok(there and title not in texts() and inplayer(),f'Back closes {path[-1]}')
    menu('Subtitles','Find subtitles online'); time.sleep(1); pick('French'); time.sleep(4); a='French subtitles' in texts(); key(4); time.sleep(1.5); b='Find subtitles' in texts(); key(4); time.sleep(1.5); ok(a and b and 'Find subtitles' not in texts() and inplayer(),f'online search: Back to the languages, then out {a} {b}')
    menu('Subtitles','Appearance','Move and resize the first'); a=any('Done' in x for x in texts()); key(4); time.sleep(1); ok(a and not any('Done' in x for x in texts()) and inplayer(),'Back ends moving')
    leaving()
def audio2():
    print('   nothing playing:',sounds()); p=start('Ztwoq'); print('   started',p,pos(),top(),playing()); shot('a1'); rewind(); print('   rewound',pos(),top()); resume(); time.sleep(3); print('   playing',pos(),playing(),sounds(),texts()[:12]); shot('a2')
    for l in ('Tamil','Hindi','English','Malayalam'):
        pause(); menu('Audio',l); time.sleep(1); rewind(); resume(); time.sleep(5); s=sounds(); ok(len(s)==1 and playing(),f'sound changed to {l}: one sound {len(s)}')
    play(film('Zmpq')); time.sleep(8); resume(); time.sleep(3); s=sounds(); ok(len(s)==1,f'another film from the TV home while one plays: one sound {len(s)}'); leave(); time.sleep(4); ok(not sounds(),'after leaving: silence')
def leaving():
    if not TV: return
    for i in range(3):
        if not inplayer(): start('Ztwoq'); 
        rewind(); a='Ztwoq' in texts(); key(4); time.sleep(1.5); b='Ztwoq' in texts(); c=inplayer(); key(4); time.sleep(2.5); ok(a and not b and c and not inplayer(),f'Back hides the buttons, the next one leaves (buttons {a} then {b}, left {not inplayer()})')
def boxes():
    if not TV: return
    dash(); tap('Sign in a device (Quick Connect)',scroll=5); time.sleep(3); shot('box'); print('   keyboard','mInputShown=true' in sh('shell','dumpsys','input_method')); n=0
    while 'CODE' in texts() and n<4: key(4); time.sleep(1.5); n+=1
    print('   Back presses to close the box',n,'keyboard now','mInputShown=true' in sh('shell','dumpsys','input_method'),texts()[:8]); ok(n in(1,2) and 'Dashboard' in ' '.join(texts()),'box closed, still on the Dashboard')
def new2(): setapp('NEW',APK); signin(NEWSRV); openapp(); T(audio2)
def state():
    t=sh('shell','dumpsys','media_session'); m=re.search(PKG.replace('.','\\.')+r'.*?state=PlaybackState \{state=(?:[A-Z]+\()?(\d+)\)?, position=(\d+)',t,re.S); return (int(m.group(1)),int(m.group(2))) if m else (0,0)
def reqs(): return open('/tmp/slow.log').read().splitlines()
def lg():
    r=[l for l in sh('logcat','-d','-v','time','-s','PXLOG:*').splitlines() if re.search(r'state \[|loadError|playerFailed|Failed|audioTrackInit|audioTrackRel|DecoderInit|positionDisc|audioInputFormat|isPlaying|audioTrackUnder|internalError',l)]; sh('logcat','-c'); return [l[6:18]+' '+l.split('PXLOG',1)[1][8:150] for l in r]
def switching():
    ids={'Malayalam':'2','Tamil':'3','Hindi':'4','English':'5'}
    for t,ls in (('Zbigq',('Hindi','Tamil','Malayalam','Tamil')),('Zmixq',('Tamil','Hindi','Tamil','Malayalam','Tamil'))):
        start(t); resume(); time.sleep(15); lg(); print('  ====',t,pos())
        for l in ls:
            n=len(reqs()); pause(); menu('Audio'); lg(); p0=pos(); pick(l); key(126); time.sleep(14); L=lg(); p1=pos(); q=len(reqs())-n
            got=[re.search(r' id=(\w+)',x).group(1) for x in L if 'audioInputFormat' in x and ' id=' in x]
            bad=t=='Zbigq' and l=='Tamil'
            ok(p1-p0>(2 if bad else 6) and (got[:1]==[ids[l]]) and (len(set(got))==2 if bad else len(set(got))==1),f'{t}: {l}{" (cannot be played: must go back)" if bad else ""}: sounds {got}, place {p0} -> {p1}, downloads {q}')
        leave()
def has(s): return [x for x in dump() if (s.lower() in x[0].lower() if s!='20 Mbps' else x[0]==s)]
def tapon(s,last=False):
    for _ in range(5):
        g=has(s)
        if g: g=g[-1 if last else 0]; press(g[1],g[2]); time.sleep(1.5); return True
        sh('shell','input','swipe','500','1500','500','900','400'); time.sleep(1)
    print('   !! no',s,texts()[:40]); return False
def val(title):
    t=[x[0] for x in dump()]; return t[t.index(title)+1] if title in t else None
def confirms():
    sh('shell','am','start','-n',PKG+'/'+ACT) if 'ACT' in globals() else None
    tapon('Profile',last=True); time.sleep(3)
    for title in ('Direct play only','Auto-play next episode'):
        tapon(title); a=val(title); shot('ask-'+title[:4]); Q=has('?'); q=bool(Q); tapon('Cancel'); b=val(title); tapon(title); tapon('Turn o',last=True); c=val(title)
        ok(q and a==b and c is not None and c!=b,f'{title}: asks {q} {[x[0] for x in Q]}, before {a}, after Cancel {b}, after OK {c}')
    t='Streaming quality'; a=val(t); tapon(t); shot('quality'); tapon('20 Mbps'); shot('ask-quality'); tapon('Cancel'); b=val(t); tapon(t); tapon('20 Mbps'); tapon('Change',last=True); c=val(t)
    ok(a==b and c=='20 Mbps',f'{t}: before {a}, after Cancel {b}, after OK {c}')
def addfilm(n):
    open(f'media/movies/{n} (2019).strm','w').write('http://172.17.0.1:8110/x.mkv'); api('/Library/Refresh','POST')
    for _ in range(40):
        time.sleep(2)
        if api(f'/Items?Recursive=true&IncludeItemTypes=Movie&SearchTerm={n}')['TotalRecordCount']: return True
FESTS='NewYear Vishu Pooram Monsoon Onam Piravi Republic Independence Diwali Valentine EidFitr Easter Halloween Christmas'.split()
import json as _j,glob as _g
LG={os.path.basename(f)[:-5]:_j.load(open(f)) for f in _g.glob('app/src/main/assets/lang/*.json')}; LG['en']={}
def L(l,k): return LG[l].get(k,k)
def bc(**k): sh('shell','am','broadcast','-a','px.fest',*[x for a,b in k.items() for x in ('--es',a,b)]); time.sleep(1.5)
def settings(l):
    stop(); openapp(); time.sleep(2)
    if 'zed' in texts(): who(0); time.sleep(8)
    if TV:
        for q in range(5): key(19)
        for q in range(8):
            f=focused() or []
            if 'H' in f or L(l,'Profile') in f: break
            key(22)
        key(23); time.sleep(2)
        if L(l,'Settings') not in texts(): print('   where',texts()[:12],focused())
    else: tapon(L(l,'Profile'),last=True); time.sleep(2)
def down(t,n=30):
    for q in range(n):
        if TV:
            if t in (focused() or []): return True
            key(20)
        else:
            d=[x for x in dump() if x[0]==t and x[2]<H*.8]
            if d: return True
            swipe(W//2,H*.6,W//2,H*.4)
    return False
def langs():
    time.sleep(5); print('   home',texts()[:20]); shot('home-en')
    settings('en'); t=texts(); print('   settings',t[:16]); ok(down('Language'),f'Language row {focused()}')
    time.sleep(1); shot('set-en'); 
    if TV: key(23)
    else: d=[x for x in dump() if x[0]=='Language'][0]; press(d[1],d[2])
    time.sleep(2); t=texts(); ok('Deutsch' in t and any('Follows this' in x for x in t),f'Languages: {[x for x in t if x][-16:]}'); shot('lang-list')
    if TV: [key(20) for _ in range(7)]; print('   on',focused()); key(23)
    else: tapon('Deutsch')
    time.sleep(2); t=texts(); ok('Sprache' in t and 'Design' in t,f'German at once: {t[:14]} highlight {focused()}'); shot('set-de')
    stop(); openapp(); time.sleep(3); t=texts(); ok('Start' in t,f'German kept after restart {t[:10]}')
    bc(l='auto'); time.sleep(1); ok('Home' in texts(),'Automatic: English system, English app')
def regions():
    settings('en'); ok(down('Seasonal themes'),'row'); 
    if TV: key(23)
    else: tapon('Seasonal themes')
    time.sleep(3); t=texts(); print('   ',t[:44],focused()); ok(any('Automatic' in x for x in t),'Automatic region'); shot('page-auto')
    if TV: key(23)
    else: tapon('Whose festivals')
    time.sleep(2); t=texts(); print('   ',[x for x in t if x][-24:]); shot('region-list'); ok('Germany' in t and any('By the country' in x for x in t),'Region list')
    if TV: [key(20) for _ in range(4)]; print('   on',focused()); key(23)
    else: tapon('Germany')
    time.sleep(2); t=texts(); print('   ',t[:44],focused()); shot('page-germany'); ok(any('Chosen by you' in x for x in t) and (TV or any('Weihnachten' in x for x in t)),'Germany chosen, German names')
    if TV: key(20); print('   on',focused()); key(23)
    else: tapon('Epiphany') if 'Epiphany' in t else tapon('Carnival')
    time.sleep(3); t=texts(); ok(any('Try for 20' in x for x in t),f'Preview {[x for x in t if x][-7:]}'); shot('prev')
    if TV: key(23)
    else: tapon('Try for 20')
    time.sleep(3); t=texts(); shot('try'); ok(any('goes away in' in x for x in t),f'Trying {[x for x in t if "goes away" in x]}'); time.sleep(22); ok('Whose festivals' in texts(),f'Back on the page {focused()}')
    stop(); openapp(); time.sleep(2); settings('en'); down('Seasonal themes'); ok('Germany' in texts(),'Germany kept after restart')
def allof(page):
    for l in 'ml hi ta te kn ar de fr it es pt zh ja en'.split():
        bc(l=l); time.sleep(.6); shot(f'l-{l}-{page}'); t=texts(); en=[x for x in t if x in LG['ml'] and L(l,x)!=x and len(x)>3]; ok(l=='en' or not en,f'{l}: page {page} {en[:6]}')
    bc(l='en')
def every():
    bc(l='en',r='auto'); settings('en'); allof(1)
    if TV: [key(20) for _ in range(9)]
    else: swipe(W//2,H*.75,W//2,H*.25); swipe(W//2,H*.75,W//2,H*.25)
    allof(2)
    down('Seasonal themes'); 
    if TV: key(23)
    else: tapon('Seasonal themes')
    time.sleep(2); allof(4)
    stop(); openapp(); time.sleep(3); allof(0)
    if TV: key(20); key(23); time.sleep(5)
    else: tapon('Library',last=True); time.sleep(2); tapon('Movies'); time.sleep(3); tapon('Local Film'); time.sleep(4)
    allof(3); bc(l='auto')
REG=dict(india='Pongal Holi Rakhi Ganesh Navaratri Diwali Republic',germany='Karneval Oktoberfest UnityDe Martin Nikolaus Advent Christmas',france='Epiphanie Musique Bastille Easter',britain='Patrick Bonfire',usa='July4 Thanksgiving',gulf='Ramadan Saudi Uae EidFitr',italy='Carnevale Repubblica',spain='Reyes SanJuan NewYear',china='Lunar MidAutumn',japan='Sakura Tanabata NewYear',brazil='Carnaval Junina Brazil',portugal='Entrudo Liberdade PortugalDay Santos')
def fests():
    stop(); openapp(); time.sleep(3)
    for r,f in REG.items():
        for x in f.split(): bc(r=r,f=x); time.sleep(2.2); shot(f'f-{r}-{x}')
        ok(alive(),r)
    bc(r='auto')
def sysl():
    if TV: return
    if not TV: print(sh('root')); time.sleep(4)
    for loc,want in (('ta-IN','ta'),('pl-PL','en'),('en-US','en')):
        print(sh('shell','su','0','setprop','persist.sys.locale',loc),sh('shell','setprop','persist.sys.locale',loc)); sh('shell','su 0 stop; su 0 start'); sh('shell','stop'); sh('shell','start'); time.sleep(25)
        for q in range(30):
            if sh('shell','getprop','sys.boot_completed').strip()=='1' and 'package:' in sh('shell','pm','path',PKG): break
            time.sleep(3)
        time.sleep(15); key(82); openapp(); time.sleep(6); t=texts(); w=L(want,'Home'); ok(w in t,f'System {loc} ({sh("shell","getprop","persist.sys.locale").strip()}): {want} {t[:8]}'); shot('sys-'+loc)
def auto():
    if not TV: return
    for z,want in (('Europe/Berlin','Germany'),('Asia/Kolkata','India'),('Asia/Dubai','Gulf countries'),('America/Sao_Paulo','Brazil'),('Europe/London','UK & Ireland'),('Asia/Tokyo','Japan')):
        print('  ',sh('shell','service','call','alarm','3','s16',z).strip(),sh('shell','getprop','persist.sys.timezone').strip()); settings('en'); down('Seasonal themes'); f=focused(); ok(f'Automatic · {want}' in (f or []),f'Time zone {z}: {f}')
    sh('shell','service','call','alarm','3','s16','Asia/Kolkata'); bc(l='ml'); settings('ml'); down(L('ml','Seasonal themes')); f=focused(); ok(any(L('ml','Kerala') in x for x in f or []),f'Malayalam in India {f}'); bc(l='auto')
def p4(): bc(r="germany"); settings("en"); down("Seasonal themes"); tapon("Seasonal themes"); allof(4); bc(r="auto",l="auto")
import base64
FILMID=lambda t: [x['Id'] for x in api('/Items?Recursive=true&IncludeItemTypes=Movie')['Items'] if x['Name']==t][0]
MYID=lambda: api('/Users/Me')['Id']
CONF=open('/tmp/px/px.conf').read()
def views(okay):
    c=CONF if okay else CONF.replace('listen 8097;','listen 8097; location ~ /(UserViews|Views) { return 503; }')
    open('/tmp/px/px.conf','w').write(c); subprocess.run(['docker','exec','px','nginx','-s','reload']); time.sleep(2)
def notif(t='Local Film'):
    stop(); sh('shell',f"am start -n {PKG}/.MainActivity --es open_item_id {FILMID(t)} --es open_item_name '{t}'"); time.sleep(12)
def who(n):
    if TV: key(21); key(21); key(21); print('   on',focused()); [key(22) for _ in range(n)]; print('   on',focused()); key(23)
    else: g=[x for x in dump() if x[0]==('hanson','zed')[n]][0]; press(g[1],g[2]-int(W*.12))
def golib():
    if TV:
        if 'Ends at' in ' '.join(texts()): back(); time.sleep(3)
        for _ in range(8): key(19)
        for _ in range(6):
            if 'Library' in (focused() or []): break
            key(21)
        for _ in range(6):
            if 'Library' in (focused() or []): break
            key(22)
        key(23)
    else: tapon('Library',last=True)
    time.sleep(3)
def libs(): t=texts(); return 'Movies' in t and 'Shows' in t
def zed():
    try: api('/Users/New','POST',{'Name':'zed','Password':'zed1'})
    except Exception as x: print('  zed',x)
    r=api_as(None,'/Users/AuthenticateByName','POST',{'Username':'zed','Pw':'zed1'},dev='zz'); return r['User']['Id'],r['AccessToken']
def old():
    subprocess.run(['curl','-sL','-o','rel.apk','https://github.com/hansonds/PHOENIXA/releases/latest/download/PHOENIXA.apk']); setapp('2.9.0 as released','rel.apk'); signin(NEWSRV)
    views(False); notif(); print('   film page',texts()[:14]); golib(); time.sleep(4); print('   libraries (server busy)',libs()); views(True); time.sleep(25); print('   OLD: libraries once the server answers:',libs(),texts()[-14:]); shot('old-lib')
def newlib():
    notif(); t=texts(); ok('Local Film' in t and 'Play' in t or 'Resume' in t,f'Film page {t[:14]}'); golib(); time.sleep(2); ok(libs(),f'Libraries after a notification {texts()[-12:]}'); shot('lib-ok')
    views(False); notif(); golib(); time.sleep(3); print('   busy',texts()[-10:]); shot('lib-wait'); views(True); time.sleep(20); ok(libs(),'Libraries appear when the server answers again'); shot('lib-came')
    i,k=zed(); bc(pid=i,ptok=k,pname='zed'); time.sleep(1); notif(); t=texts(); ok('zed' in t,f"Who's watching {t}"); shot('who')
    who(1)
    time.sleep(9); t=texts(); ok('Local Film' in t,f'Film page as zed {t[:12]}'); golib(); time.sleep(2); ok(libs(),f'zed: libraries {texts()[-12:]}'); shot('lib-zed')
    if TV:
        key(20); 
        for _ in range(4):
            if 'Movies' in (focused() or []): break
            key(22)
        key(23)
    else: g=[x for x in dump() if x[0]=='Movies'][-1]; press(g[1],g[2]-150)
    time.sleep(6); t=texts(); ok('Local Film' in t or 'Dual Film' in t,f'Movies opens {t[:14]}')
    stop(); openapp(); 
    who(0)
    time.sleep(8)
def words():
    for r,f,l,w in (('kerala','Onam','en','ഓണാശംസകൾ'),('kerala','Christmas','en','Merry Christmas'),('kerala','Christmas','ml','ക്രിസ്മസ് ആശംസകൾ'),('kerala','Diwali','en',LG['ml']['Happy Diwali']),('germany','Christmas','en','Merry Christmas'),('germany','Karneval','en','Helau & Alaaf!'),('germany','Christmas','de','Frohe Weihnachten'),('india','Holi','ta','होली की शुभकामनाएँ'),('india','NewYear','ta',LG['ta']['Happy New Year']),('gulf','Ramadan','en','رمضان كريم'),('gulf','EidFitr','en','Eid Mubarak')):
        bc(r=r,f=f,l=l); time.sleep(2); t=texts(); ok(any(x.startswith(w) for x in t),f'{r} {f} {l}: {w}')
    bc(r='auto',l='auto')
def place():
    note='/DisplayPreferences/phoenixa?userId='+MYID()+'&client=PHOENIXA'
    if TV:
        d=api(note); d.setdefault('CustomPrefs',{})['region']='kerala'; api(note,'POST',d)
        sh('shell','service','call','alarm','3','s16','Asia/Kolkata'); settings('en'); time.sleep(3); down('Seasonal themes'); f=focused(); ok('Automatic · Kerala' in (f or []),f'TV in India, phone found Kerala: {f}')
        d=api(note); d['CustomPrefs']['region']='india'; api(note,'POST',d); settings('en'); time.sleep(3); down('Seasonal themes'); f=focused(); ok('Automatic · India' in (f or []),f'TV, phone says India: {f}')
        d['CustomPrefs']['region']='kerala'; api(note,'POST',d); sh('shell','service','call','alarm','3','s16','Europe/Berlin'); settings('en'); time.sleep(3); down('Seasonal themes'); f=focused(); ok('Automatic · Germany' in (f or []),f'TV in Germany: {f}')
    else:
        for net,w in (('in:405862','Kerala'),('in:40410','India'),('de:26201','Germany'),('in:40446','Kerala')):
            bc(net=net); settings('en'); down('Seasonal themes'); t=texts(); ok(f'Automatic · {w}' in t,f'{net}: {[x for x in t if "Automatic" in x]} account: {(api(note).get("CustomPrefs") or {}).get("region")}')
        ok(api(note)['CustomPrefs'].get('region')=='kerala','Kept in the account')
def panel9():
    try:
        subprocess.run('ffmpeg -v error -y -f lavfi -i "gradients=s=1920x1080:c0=0xffffff:c1=0xbfe3ff:c2=0xffe9b0:n=3" -frames:v 1 white.jpg',shell=True)
        for x in api('/Items?Recursive=true&IncludeItemTypes=Movie')['Items']:
            d=api(f"/Users/{MYID()}/Items/{x['Id']}"); d['Overview']='A boatman returns to his village for the harvest feast and finds an old rival waiting at the river. Before the race begins, both must decide what the family house is really worth, and who should steer the last boat home.'; d['Genres']=['Drama','Family']; api('/Items/'+x['Id'],'POST',d)
            if x['Name'] in ('Local Film','Remote Film'):
                r=urllib.request.Request(HOST+f"/Items/{x['Id']}/Images/Backdrop/0",method='DELETE',headers={'Authorization':f'MediaBrowser Client="test", Device="test", DeviceId="test", Version="1", Token="{TOK}"'}); 
                try: urllib.request.urlopen(r,timeout=20)
                except Exception as q: print('  del',q)
                r=urllib.request.Request(HOST+f"/Items/{x['Id']}/Images/Backdrop",method='POST',data=base64.b64encode(open('white.jpg','rb').read()),headers={'Content-Type':'image/jpeg','Authorization':f'MediaBrowser Client="test", Device="test", DeviceId="test", Version="1", Token="{TOK}"'}); print('  img',urllib.request.urlopen(r,timeout=20).status)
    except Exception as x: print('  prep',repr(x))
    bc(r='',l='en'); stop(); openapp(); time.sleep(4)
    if 'zed' in texts(): who(0); time.sleep(8)
    shot('p-none')
    for f in ('Onam','Christmas','Pooram'):
        bc(r='kerala',f=f)
        for q in range(3): time.sleep(4); shot(f'p-{f}-{q}')
PH=None
def phone(): # the same person on "a phone"
    global PH
    if PH is None:
        h='MediaBrowser Client="PHOENIXA", Device="Phone", DeviceId="ph1", Version="1"'
        r=urllib.request.Request(HOST+'/Users/AuthenticateByName',method='POST',headers={'Content-Type':'application/json','Authorization':h},data=json.dumps({'Username':USER,'Pw':PW}).encode()); d=json.loads(urllib.request.urlopen(r,timeout=20).read()); PH=(h+f', Token="{d["AccessToken"]}"',d['User']['Id'],d['AccessToken'])
    return PH
def pa(path,body=None,method='POST'):
    r=urllib.request.Request(HOST+path,method=method,headers={'Content-Type':'application/json','Authorization':phone()[0]},data=json.dumps(body).encode() if body is not None else (b'' if method=='POST' else None))
    with urllib.request.urlopen(r,timeout=20) as x: t=x.read(); return json.loads(t) if t else x.status
def tvs(): return [x for x in pa(f'/Sessions?controllableByUserId={phone()[1]}&activeWithinSeconds=1800',method='GET') if x['Client']=='PHOENIXA' and x['DeviceId']!='ph1' and x.get('SupportsRemoteControl')]
def cmd(c,w=.6): pa(f"/Sessions/{tvs()[0]['Id']}/Command/{c}"); time.sleep(w)
def pst(c,w=1.5): pa(f"/Sessions/{tvs()[0]['Id']}/Playing/{c}"); time.sleep(w)
def remotetv():
    stop(); openapp(); t=tvs(); ok(len(t)==1,f'TV is offered: {[(x["DeviceName"],x["SupportedCommands"]) for x in t]}')
    for r in (1,2):
        print('   round',r); cmd('GoHome',3)
        for _ in range(4): cmd('MoveUp')
        f0=focused(); print('   up:',f0); 
        for _ in range(5): cmd('MoveLeft')
        f1=focused(); cmd('MoveRight'); f2=focused(); ok(f1!=f2 and f2,f'right moves: {f1} → {f2}')
        cmd('Select',4); t=texts(); ok('Library' in t and any('libraries' in x for x in t),f'OK opens Library {t[:12]}'); shot(f'r{r}-lib')
        cmd('MoveDown'); cmd('MoveRight'); print('   on',focused()); cmd('Select',6); t=texts(); print('   ',t[:14]); ok('Recently Added' in t or 'A – Z' in t,'OK opens the library'); shot(f'r{r}-movies')
        cmd('Back',3); t=texts(); ok(any('libraries' in x for x in t),'Back'); 
        s=tvs()[0]['Id']; pa(f'/Sessions/{s}/Command',{'Name':'SendString','Arguments':{'String':'Local'}}); time.sleep(6); t=texts(); ok('Local Film' in t,f'Search from the phone {t[:16]}'); shot(f'r{r}-search')
        cmd('GoHome',4); t=texts(); ok('More Info' in t,f'Home {t[:10]}')
        pa(f"/Sessions/{s}/Playing?playCommand=PlayNow&itemIds={FILMID('Local Film')}"); time.sleep(14); ok('PlayerActivity' in ' '.join(top()),f'Plays {top()}')
        p=lambda: (tvs()[0].get('PlayState') or {}); n=tvs()[0].get('NowPlayingItem') or {}; ok(n.get('Name')=='Local Film',f'Server says it plays {n.get("Name")}')
        pst('PlayPause',4); a=p(); ok(a.get('IsPaused'),f'Pause {a.get("IsPaused")} {a.get("PositionTicks",0)//10**7}s'); shot(f'r{r}-paused'); pst('PlayPause',4); ok(not p().get('IsPaused'),'Play again')
        b=p().get('PositionTicks',0)//10**7; pst('FastForward',1); pst('FastForward',1); pst('FastForward',12); c=p().get('PositionTicks',0)//10**7; ok(c-b>25,f'Forward {b} → {c} s')
        cmd('MoveDown',2); print('   player',focused(),texts()[:12]); cmd('Back',2); cmd('Back',4); print('   ',top()); 
        if 'PlayerActivity' in ' '.join(top()): cmd('Back',4)
        ok('PlayerActivity' not in ' '.join(top()),'Back leaves the film')
        cmd('GoHome',3)
        for _ in range(3): cmd('Back',1)
        time.sleep(2); ok('nova' in ' '.join(top()) and len(tvs())==1,f'Back on Home does not leave PHOENIXA {top()}')
        # a question box is a window of its own
        cmd('GoHome',3); settings('en'); time.sleep(2)
        for _ in range(12):
            if 'Direct play only' in (focused() or []): break
            cmd('MoveDown')
        cmd('Select',2); t=texts(); ok('Cancel' in t,f'Question {t[-6:]} {focused()}'); shot(f'r{r}-ask'); cmd('Back',2); ok('Cancel' not in texts(),'Back closes it')
        if r==1: cmd('GoHome',3); home0()
def caps(): return (tvs()[0].get('Capabilities') or {}).get('AppStoreUrl')
def say(t=None,done=False):
    a={'String':''}
    if t is not None: a['PhoenixaText']=t
    if done: a['PhoenixaDone']='true'
    pa(f"/Sessions/{tvs()[0]['Id']}/Command",{'Name':'SendString','Arguments':a})
def typing_tv():
    stop(); openapp(); cmd('GoHome',3); cmd('MoveDown'); cmd('MoveUp'); ok(not caps(),f'Home: no text box {caps()!r}'); cmd('GoToSearch',4); c=caps(); ok(bool(c) and c.startswith('phoenixa-typing|0|0|'),f'Search box is told {c!r}')
    for w in ('Lo','Loc','Local','Local Film'): say(w); time.sleep(.3)
    time.sleep(3); t=texts(); ok('Local Film' in t,f'Letters arrive, results {t[:14]}'); shot('y-1')
    for w in ('e','ee','l','lo','fi','fil','film','local film','sh','sho','show','local','a','an','film'): say(w); time.sleep(1.3)
    ok(infront() and 'film' in texts(),'Many searches, more and fewer results: still there'); shot('y-2')
    cmd('MoveDown',1); [cmd('MoveRight',.3) for _ in range(4)]; time.sleep(1); print('   on',focused(),caps()); ok(not caps(),'On a result: no text box'); pid=sh('shell','pidof',PKG)
    cmd('GoToSearch',3); ok(bool(caps()),f'Search button: back to the box {caps()!r}'); say('local film'); time.sleep(3)
    cmd('Select',4); c=caps(); ok(c.split('|')[1]=='1',f'OK: open for typing {c!r}'); shot('y-kb'); say('Local'); time.sleep(3); shot('y-kb2'); say('Local Film',True); time.sleep(4); c=caps(); t=texts(); ok(c and c.split('|')[1]=='0' and 'Local Film' in t,f'Done closes it {c!r} {t[:12]}'); shot('y-3')
    ok(pid==sh('shell','pidof',PKG),'never restarted')
    say('zoq'); time.sleep(.55); say(''); time.sleep(3); t=texts(); ok('Find something to watch' in t,f'Search given up half way: the page is empty, not waiting {t[-3:]}'); shot('y-empty'); say('qqzz'); time.sleep(3); ok('No results' in texts(),'No results is said')
    cmd('GoHome',3); ok(not caps(),'Home again: no text box')
def typing_ph():
    stop(); openapp(); v=FakeTv(); seen=[]; t0=time.time(); small=None
    while time.time()-t0<16 and 'Use as remote' not in texts(): pass
    shot('y-tab'); time.sleep(4); shot('y-small'); sm=[x for x in dump() if x[0]=='Use as remote'][-1]; print('   small',sm); sh('shell','input','tap',str(sm[1]),str(sm[2])); time.sleep(.7); shot('y-again'); ok('Library' in texts(),'First tap only brings the words'); time.sleep(4); shot('y-small2')
    sm=[x for x in dump() if x[0]=='Use as remote'][-1]; x,y=str(sm[1]),str(sm[2]); sh('shell',f'input tap {x} {y}; sleep 0.8; input tap {x} {y}'); time.sleep(3); t=texts(); ok('Connected to Living Room TV' in t,f'Second tap opens {t}'); ok(not any('Search on the TV' in x for x in t),'No search box'); shot('y-remote')
    def cap(u): v.post('/Sessions/Capabilities/Full',{'PlayableMediaTypes':['Video'],'SupportsMediaControl':True,'SupportedCommands':['MoveUp','MoveDown','Select','Back','GoHome','GoToSearch','SendString','VolumeUp'],'AppStoreUrl':u})
    tapon('Keyboard'); time.sleep(1); shot('y-toast'); ok('Type here. It appears on the TV' not in texts(),'No text box: no keyboard'); v.take()
    cap('phoenixa-typing|0|0|Movie name'); time.sleep(5); ok('Type here. It appears on the TV' not in texts(),'Only passing over it: nothing pops up')
    tapon('Search'); time.sleep(3); ok('Type here. It appears on the TV' in texts(),'Search button: keyboard'); shot('y-type'); v.take(); typ('Local Film'); time.sleep(2); g=v.take(); ok(v.args.get('PhoenixaText')=='Local Film' and set(g)=={'SendString'},f'{g} {v.args}'); sh('shell','input','keyevent','67'); v.take(); ok(v.args.get('PhoenixaText')=='Local Fil',f'Backspace {v.args}'); shot('y-typed')
    sh('shell','input','keyevent','66'); v.take(); ok(v.args.get('PhoenixaDone')=='true' and v.args.get('PhoenixaText')=='Local Fil',f'Done {v.args}'); time.sleep(1); ok('Type here. It appears on the TV' not in texts(),'closed')
    cap(''); time.sleep(4); cap('phoenixa-typing|1|1|Password'); time.sleep(5); ok('Type here. It appears on the TV' in texts(),'Opened on the TV: keyboard by itself'); typ('ab'); time.sleep(1); shot('y-pass'); v.take(); tapon('Done'); v.take(); ok(v.args.get('PhoenixaText')=='ab',str(v.args))
    v.close(); back(); time.sleep(2)
    for l in 'en ml ta te kn hi de fr ja'.split(): bc(l=l); time.sleep(2); shot('y-b-'+l)
    bc(l='auto')
def typing(): (typing_tv if TV else typing_ph)()
def leavefilm():
    P=lambda: ' '.join(sh('shell','dumpsys','activity','activities').split()); alive_=lambda: 'player.PlayerActivity' in P().replace('.nova/.player','player') or '/.player.PlayerActivity' in P()
    now=lambda: ((tvs()[0].get('NowPlayingItem') or {}).get('Name'))
    stop(); openapp(); cmd('GoHome',3); f=FILMID('Local Film')
    for how in ('phone','key'):
        pa(f"/Sessions/{tvs()[0]['Id']}/Playing?playCommand=PlayNow&itemIds={f}"); time.sleep(20); ok('org.phoenicx.nova/' in sh('shell','dumpsys','media_session') and now()=='Local Film',f'{how}: film plays {now()}')
        cmd('GoToSearch',5) if how=='phone' else (key(84),time.sleep(6)); 
        if how=='key': key(4); time.sleep(1)
        ok('MainActivity' in ' '.join(top()) or how=='key',f'Search in front {top()}'); time.sleep(2); m=sh('shell','dumpsys','media_session'); print('   page still listed',alive_()); ok('org.phoenicx.nova/' not in m,'The player is closed (no media session)'); ok(now() is None,f'Server: nothing plays {now()}'); print('   place',ud(f),api(f'/UserItems/{f}/UserData?userId={UID}').get('PlaybackPositionTicks',0)//10**7); shot('q-'+how)
    openapp(); cmd('GoHome',3); cmd('MoveDown'); cmd('MoveUp'); cmd('GoToSearch',4); say('Local Film'); time.sleep(4); t=texts(); ok('Local Film' in t,f'Search works after it {t[-5:]}')
    pa(f"/Sessions/{tvs()[0]['Id']}/Playing?playCommand=PlayNow&itemIds={f}"); time.sleep(14); cmd('GoToSearch',2); pa(f"/Sessions/{tvs()[0]['Id']}/Playing?playCommand=PlayNow&itemIds={FILMID('Zoldq')}"); time.sleep(16); n=now(); m=sh('shell','dumpsys','media_session').count('org.phoenicx.nova/'); print('   sessions',m); ok(n=='Zoldq','A new film right after: only that one plays '+str(n)); cmd('Back',2); cmd('Back',5); t=texts(); ok('Search' in t and 'PlayerActivity' not in ' '.join(top()),'Back from it: the search, no old film')
def sbtn():
    stop(); openapp(); shot('s-home'); ok('Search' not in texts(),'Bar without Search'); tapon('Library',last=True); time.sleep(3); shot('s-lib'); d=[x for x in dump() if x[0]=='Search']; ok(len(d)==1 and d[0][1]>W*.75 and d[0][2]<H*.9,f'Button above the bar {d}')
    tapon('Search'); time.sleep(2); t=texts(); ok('Find something to watch' in t,'It opens the search page'); shot('s-search'); typ('Local'); time.sleep(3); ok('Local Film' in texts(),'and searches'); key(4); time.sleep(1); shot('s-x'); 
    if 'Find something to watch' in texts() or 'Voice' in texts(): key(4); time.sleep(2)
    ok('Favorites' in texts(),'Back: the Library'); bc(l='ml'); time.sleep(2); shot('s-ml'); bc(l='auto')
def home0():
    sh('shell','input','keyevent','3'); time.sleep(5); t=tvs(); ok(not t,f'TV not offered after leaving PHOENIXA {len(t)}'); sh('shell','am','start','-n',PKG+'/.MainActivity'); time.sleep(9); t=tvs(); ok(len(t)==1,'Offered again when it is back')
def party():
    zed(); stop(); openapp(); cmd('GoHome',3); hit=False
    for c in ['MoveUp']*4+['MoveRight']*6+['MoveDown']+['MoveRight']*3+['MoveUp']+['MoveRight']*4:
        cmd(c)
        if 'Watch together' in (focused() or []): hit=True; break
    ok(hit,f'on Watch together {focused()}'); cmd('Select',3); t=texts(); ok('Start a watch party' in t,f'its box opens {t[-6:]}'); shot('w-box')
    cmd('Back',2); ok('Start a watch party' not in texts(),'Back closes the box'); cmd('Select',3)
    for _ in range(3):
        if 'Start a watch party' in (focused() or []): break
        cmd('MoveDown')
    print('   on',focused()); cmd('Select',8); tk=api_as(None,'/Users/AuthenticateByName','POST',{'Username':'zed','Pw':'zed1'},'zed')['AccessToken']
    g=api_as(tk,'/SyncPlay/List',dev='zed'); ok(bool(g),f'group {g}'); L=FILMID('Local Film')
    api_as(tk,'/SyncPlay/Join','POST',{'GroupId':g[0]['GroupId']},'zed'); time.sleep(2); api_as(tk,'/SyncPlay/SetIgnoreWait','POST',{'IgnoreWait':True},'zed'); time.sleep(2); shot('w-group')
    api_as(tk,'/SyncPlay/SetNewQueue','POST',{'PlayingQueue':[L],'PlayingItemPosition':0,'StartPositionTicks':0},'zed'); time.sleep(20); print('  ',top(),playing()); ok('PlayerActivity' in ' '.join(top()),'the other person starts a film: it opens here')
    if not playing(): api_as(tk,'/SyncPlay/Unpause','POST',{},'zed'); time.sleep(6)
    ok(playing(),'plays'); shot('w-play')
    for r in (1,2):
        api_as(tk,'/SyncPlay/Pause','POST',{},'zed'); time.sleep(5); ok(not playing(),'pause by the other person'); api_as(tk,'/SyncPlay/Unpause','POST',{},'zed'); time.sleep(6); ok(playing(),'play by the other person')
        pst('PlayPause',5); ok(not playing(),"pause by the phone in the party"); pst('PlayPause',7); ok(playing(),'play by the phone')
    cmd('Back',1); cmd('Back',4); print('  ',top()); cmd('GoHome',3); f=focused(); cmd('MoveDown'); cmd('MoveRight'); print('   ',f,focused()); ok(len(tvs())==1,'still a remote after the film')
def words():
    stop(); openapp(); time.sleep(4); v=FakeTv(); t0=time.time()
    for i in range(12): shot(f'w{i:02d}'); print('   ',i,round(time.time()-t0,1)); time.sleep(1.5)
    tapon('Library',last=True); time.sleep(2); shot('w-lib'); v.close()
def fps():
    t0=time.time(); 
    for _ in range(10): cmd('MoveRight',0)
    print(f'   10 presses in {time.time()-t0:.1f} s')
# ---- phone: python plays the TV
class FakeTv:
    def __init__(s,name='Living Room TV',dev='tv1',user=USER,pw=PW,vol=True):
        import websocket,threading
        h=f'MediaBrowser Client="PHOENIXA", Device="{name}", DeviceId="{dev}", Version="1"'
        r=urllib.request.Request(HOST+'/Users/AuthenticateByName',method='POST',headers={'Content-Type':'application/json','Authorization':h},data=json.dumps({'Username':user,'Pw':pw}).encode()); d=json.loads(urllib.request.urlopen(r,timeout=20).read()); s.h=h+f', Token="{d["AccessToken"]}"'; s.got=[]
        s.last={}; s.ws=websocket.create_connection(HOST.replace('http','ws')+f'/socket?ApiKey={d["AccessToken"]}&deviceId={dev}',header=['Authorization: '+s.h])
        def rd():
            while True:
                try: m=json.loads(s.ws.recv())
                except Exception: return
                if m['MessageType']=='ForceKeepAlive': s.ws.send('{"MessageType":"KeepAlive"}')
                elif m['MessageType'] in('GeneralCommand','Playstate','Play'): x=m['Data']; s.last=x; s.got.append(x.get('Name') or x.get('Command') or x.get('PlayCommand')); s.args=x.get('Arguments')
        threading.Thread(target=rd,daemon=True).start()
        def ka():
            while True:
                time.sleep(20)
                try: s.ws.send('{"MessageType":"KeepAlive"}')
                except Exception: return
        threading.Thread(target=ka,daemon=True).start()
        s.post('/Sessions/Capabilities/Full',{'PlayableMediaTypes':['Video'],'SupportsMediaControl':True,'SupportedCommands':['MoveUp','MoveDown','MoveLeft','MoveRight','Select','Back','GoHome','GoToSearch','SendString']+(['VolumeUp','VolumeDown','ToggleMute'] if vol else [])})
    def post(s,path,body): urllib.request.urlopen(urllib.request.Request(HOST+path,method='POST',headers={'Content-Type':'application/json','Authorization':s.h},data=json.dumps(body).encode()),timeout=20).read()
    def close(s): s.ws.close()
    def take(s): time.sleep(1.5); g=s.got[:]; s.got.clear(); return g
def remotephone():
    stop(); openapp(); time.sleep(3); ok('Use as remote' not in texts(),'No TV: no button'); shot('f-none')
    zed(); z=FakeTv('Other TV','tvz','zed','zed1'); time.sleep(13); ok('Use as remote' not in texts(),"Another person's TV: no button"); z.close()
    v=FakeTv(); time.sleep(12); ok('Use as remote' in texts(),'Same person: the button is there'); shot('f-tab'); time.sleep(12); shot('f-tab-small')
    for p in ('Library','Search','Profile'): tapon(p,last=True); time.sleep(3); ok('Use as remote' in texts(),f'Button on {p}'); shot('f-'+p)
    tapon('Home',last=True); time.sleep(2)
    for r in (1,2):
        print('   round',r); tapon('Use as remote'); time.sleep(3); t=texts(); print('   ',t); ok('Connected to Living Room TV' in t and 'Library' not in t,'Remote page'); shot(f'f-remote{r}'); v.take()
        for n,w in (('Up','MoveUp'),('Down','MoveDown'),('Left','MoveLeft'),('Right','MoveRight'),('OK','Select'),('Back','Back'),('Home','GoHome'),('Search','GoToSearch'),('Rewind','Rewind'),('Play','PlayPause'),('Fast forward','FastForward'),('Next episode','NextTrack'),('Quieter','VolumeDown'),('Mute','ToggleMute'),('Louder','VolumeUp')):
            d=[x for x in dump() if x[0]==n]
            if not d or d[0][2]>H*.9: swipe(W*.04,H*.8,W*.04,H*.45); d=[x for x in dump() if x[0]==n]
            if not d: ok(False,f'{n} not found'); continue
            sh('shell','input','tap',str(d[0][1]),str(d[0][2])); g=v.take(); ok(g==[w],f'{n} → {g}')
        d=[x for x in dump() if x[0]=='Right']
        if not d: swipe(W*.04,H*.4,W*.04,H*.8); d=[x for x in dump() if x[0]=='Right']
        x,y=str(d[0][1]),str(d[0][2]); sh('shell',f'input tap {x} {y}; input tap {x} {y}; input tap {x} {y}'); g=v.take(); ok(g==['MoveRight']*3,f'3 quick taps → {len(g)}')
        sh('shell','input','swipe',x,y,x,y,'2000'); g=v.take(); ok(4<=len(g)<=14 and set(g)=={'MoveRight'},f'held 2 s → {len(g)}')
        swipe(W*.04,H*.8,W*.04,H*.4); d=[x for x in dump() if 'Search on the TV' in x[0]]; print('   field',d); sh('shell','input','tap',str(d[0][1]),str(d[0][2])); time.sleep(2); typ('Local Film'); shot(f'f-type{r}'); sh('shell','input','keyevent','66'); g=v.take(); ok(g==['SendString'] and v.args=={'String':'Local Film'},f'Typing {g} {v.args}')
        if 'Remote' not in texts(): swipe(W*.04,H*.4,W*.04,H*.8)
        if r==1:
            i=FILMID('Local Film'); v.post('/Sessions/Playing',{'ItemId':i,'MediaSourceId':i,'CanSeek':True,'PositionTicks':0,'PlayMethod':'DirectPlay'}); time.sleep(5); t=texts(); ok('Local Film' in t,f'Shows what plays {t}'); shot('f-playing'); v.post('/Sessions/Playing/Stopped',{'ItemId':i,'MediaSourceId':i,'PositionTicks':0}); time.sleep(2)
        for _ in range(3):
            if any('Connected' in x for x in texts()): back(); time.sleep(2)
        ok('Library' in texts(),'Back to the app')
    w2=FakeTv('Bedroom TV','tv2',vol=False); time.sleep(12); tapon('Use as remote'); time.sleep(3); tapon('Connected to'); time.sleep(2); t=texts(); ok('Bedroom TV' in t and 'Living Room TV' in t,f'Two TVs {t[-8:]}'); shot('f-two'); tapon('Bedroom TV'); time.sleep(2); tapon('Up'); g=w2.take(); ok(g==['MoveUp'],f'Bedroom {g}'); w2.close(); v.close(); time.sleep(8); t=texts(); ok(any("isn't connected" in x for x in t),f'Both off {t[:4]}'); shot('f-off'); back(); time.sleep(12); ok('Use as remote' not in texts(),'Button gone')
SEEN={}
def judge(l,name,ts):
    cur=LG[l]; vals=set(cur.values()); bad=[]
    for t in ts:
        t=t.strip()
        if t in LG['ml'] and cur.get(t,t)!=t and t not in vals: bad.append('EN:'+t); continue
        if l!='en' and t not in vals:
            for o in LG:
                if o not in (l,'en') and len(t)>2 and t in OV[o] and not t.isascii(): bad.append(o+':'+t); break
    if l=='ml':
        for t in ts:
            if re.search('[A-Za-z]{3}',t) and t not in vals: SEEN.setdefault(t,name)
    return bad
OV={}
def cyc(name,deep=3,langs=('ml','ta','de')):
    OV.update({o:set(LG[o].values()) for o in LG}); allbad=[]
    for l in langs:
        bc(l=l); time.sleep(1); ts=texts(); shot(f'{name}-{l}')
        if l==langs[0] and deep and not TV:
            for k in range(deep):
                swipe(W*.5,H*.75,W*.5,H*.35); n=texts(); 
                if set(n)<=set(ts): break
                ts+=n
                if k==0: shot(f'{name}-{l}2')
            for k in range(deep+1): swipe(W*.5,H*.35,W*.5,H*.75,200)
        b=judge(l,name,ts); allbad+=[f'{l}|{x}' for x in dict.fromkeys(b)]
    bc(l='en'); time.sleep(1); ts=texts(); allbad+=['en|'+o+':'+t for t in ts for o in LG if o!='en' and len(t)>2 and not t.isascii() and t in OV[o]][:4]
    ok(not allbad,f'{name}: {allbad[:14]}')
def langhome():
    bc(l='en'); stop(); openapp(); time.sleep(3); t=texts(); ok(any('Recently Added' in x for x in t),f'English {[x for x in t if "Added" in x]}')
    for l in ('ml','ta','hi','de','ar','ja','en'):
        bc(l=l); t=texts(); w=LG[l].get('Recently Added · {0}','Recently Added · {0}').split(' · ')[0]; ok(any(x.startswith(w) for x in t),f'{l}: {w} | {[x for x in t if "·" in x]}'); shot('h-'+l)
    # a refresh of the rows must not bring the old language back
    bc(l='ta'); stop(); openapp(); time.sleep(4); bc(l='ml'); golib2('ml'); t=texts(); w=LG['ml']['Recently Added · {0}'].split(' · ')[0]; ok(any(x.startswith(w) for x in t) and not any(x.startswith(LG['ta']['Recently Added · {0}'].split(' · ')[0]) for x in t),f'after leaving Home and coming back {[x for x in t if "·" in x]}'); bc(l='en')
def golib2(l):
    if TV: return
    tapon(L(l,'Library'),last=True); time.sleep(3); tapon(L(l,'Home'),last=True); time.sleep(5)
def langpages():
    stop(); openapp(); cyc('home')
    if not TV:
        for p in ('Library','Search','Profile'): tapon(p,last=True); time.sleep(3); cyc(p.lower(),4)
        t=texts(); print('   settings order',t[:40])
        for r in ('Seasonal themes','Downloads'):
            tapon('Profile',last=True); time.sleep(2); tap(r,scroll=4); time.sleep(3); cyc(r.split()[0],2); back(); time.sleep(1)
    openfilm() if not TV else None
    if not TV: cyc('film',3)
def langdash():
    dash(); 
    for t in ('Overview','Torvia','Watching now','Users','Libraries','Playback','Devices','Activity','Scheduled tasks','Plugins','Server','Networking','API keys','Logs','Backups'):
        section(t); time.sleep(2); cyc('d-'+t.replace(' ','_'),6 if t in('Playback','Server','Networking','Users') else 3,('ml','de'))
    if not TV:
        section('Users'); d=[x for x in dump() if x[0]=='hanson']; press(*d[-1][1:3]); time.sleep(3); cyc('d-user',6,('ml','de')); back(); time.sleep(1)
        section('Libraries'); tap('Settings',scroll=2); time.sleep(4)
        for p in ('General','Details','Pictures','Subtitles','Previews & intros'): tap(p,last=False); time.sleep(2); cyc('d-lib-'+p.split()[0],6,('ml','ta'))
    print('LATIN in ml:'); [print('   ',n,'|',t) for t,n in SEEN.items()]
def setorder():
    settings('en'); time.sleep(2); a=[]
    for k in range(6):
        for x in dump():
            if x[0] in ('Dashboard','Quick Connect','Downloads','Appearance','APPEARANCE','Playback','PLAYBACK','Notifications','NOTIFICATIONS') and x[2]>H*.1 and x[2]<H*.86 and x[0].upper() not in a: a.append(x[0].upper())
        if k==0: shot('set0')
        if TV: key(20,20,20)
        else: swipe(W*.5,H*.75,W*.5,H*.4)
    ok(a.index('APPEARANCE')<a.index('PLAYBACK'),f'order {a}')
def lang2():
    langhome(); dash()
    for t in ('Overview','Libraries','Scheduled tasks','Users'): section(t); time.sleep(2); cyc('d-'+t.replace(' ','_'),2,('ml','ta','de','kn'))
    bc(l='ml'); stop(); openapp(); time.sleep(3); shot('z-home'); 
    if not TV:
        tapon(L('ml','Search'),last=True); time.sleep(2); shot('z-search'); tapon(L('ml','Library'),last=True); time.sleep(3); g=[x for x in dump() if x[0]=='Movies']; press(g[0][1],g[0][2]-(0 if len(g)>1 else 160)); time.sleep(5); tapon('Local Film'); time.sleep(5); shot('z-film')
    bc(l='en'); stop(); openapp(); time.sleep(3); shot('z-en')
def look3():
    dash(); 
    for l in ('en','ml','ta'):
        bc(l='en')
        for t in ('Overview','Libraries','Users','Plugins'): section(t); bc(l=l); time.sleep(1); shot(f'y-{t}-{l}'); bc(l='en')
    bc(l='ml')
    if not TV: tapon(L('ml','Search'),last=True); time.sleep(2); shot('y-search')
    ok(bool(alive()),'runs')
def topart():
    panel9()
    for f in ['Onam','Piravi']: bc(r='kerala',f=f); time.sleep(1.5); shot('t-'+f)
    bc(r='kerala',f='Onam'); time.sleep(2)
    if TV:
        cmd('GoHome',3); 
        for q in range(3): key(20); time.sleep(2.5); print('   ',focused()); shot(f't-row{q}')
        for q in range(4): key(19); time.sleep(1.5)
        shot('t-back'); 
        for q in range(5):
            if 'More Info' in (focused() or []): break
            key(20 if q==0 else 22); time.sleep(1.5)
        print('   ',focused()); key(23); time.sleep(6); t=texts(); ok('More Info' not in t and 'Home' in t or 'Play' in t,f'More Info by the remote {t[:14]}'); shot('t-film')
    else:
        swipe(W*.5,H*.7,W*.5,H*.62); time.sleep(1); shot('t-scroll1'); swipe(W*.5,H*.7,W*.5,H*.4); time.sleep(1); shot('t-scroll2'); swipe(W*.5,H*.4,W*.5,H*.85); time.sleep(2)
        tapon('Watch together'); time.sleep(3); x=texts(); ok('Start a watch party' in x,'Watch together by touch'); back(); time.sleep(2); a=texts(); swipe(W*.8,H*.3,W*.2,H*.3,250); time.sleep(2); b=texts(); ok(a!=b,'swiping the banner changes the film'); tapon('More Info'); time.sleep(5); t=texts(); ok('More Info' not in t,f'More Info by touch {t[:10]}')
def sec(x): return (x or 0)//10**7
def ontv_phone():
    F=FILMID('Dual Film'); nid=F.replace('-','')
    def film(t='Dual Film'): sh('shell',f"am start -n {PKG}/.MainActivity --es open_item_id {FILMID(t)} --es open_item_name '{t}'"); time.sleep(7)
    notif('Dual Film'); ok('Go to Series' not in texts() and 'Play' in texts() and 'Play on TV' not in texts(),'No TV: no button on the film page')
    v=FakeTv(); time.sleep(12); t=texts(); ok('Play on TV' in t,f'Button on the film page {t[:14]}'); shot('o-film')
    v.take(); tapon('Play on TV'); time.sleep(1); g=v.take(); x=v.last; ok(g==['PlayNow'] and x['ItemIds'][0].replace('-','')==nid,f'TV told {g} {x}')
    t=texts(); ok('Remote' in t and any('Starting on Living Room TV' in q for q in t),f'Remote opens {t[:12]}'); shot('o-starting')
    v.post('/Sessions/Playing',{'ItemId':F,'MediaSourceId':F,'CanSeek':True,'PositionTicks':300*10**7,'PlayMethod':'DirectPlay'}); time.sleep(5); t=texts(); ok('Dual Film' in t and 'Stop' in t,f'Shows the film {t}'); shot('o-remote')
    d=[q for q in dump() if q[0]=='Seek'][0]; sh('shell','input','tap',str(int(W*.5)),str(d[2])); g=v.take(); ok(g==['Seek'],f"tap on the bar {g} {sec(v.last.get('SeekPositionTicks'))} s"); shot('o-seek')
    sh('shell','input','swipe',str(int(W*.5)),str(d[2]),str(int(W*.75)),str(d[2]),'600'); g=v.take(); ok(g==['Seek'],f"pull {g} {sec(v.last.get('SeekPositionTicks'))} s")
    tapon('Stop'); g=v.take(); ok(g==['Stop'],f'Stop {g}'); v.post('/Sessions/Playing/Stopped',{'ItemId':F,'MediaSourceId':F,'PositionTicks':0}); v.close(); time.sleep(9)
    for r in (1,2):
        print('   round',r); notif('Local Film'); tapon('Resume') if 'Resume' in texts() else tapon('Play'); time.sleep(14); ok('PlayerActivity' in ' '.join(top()),'Plays on the phone'); shot(f'o-play{r}')
        v=FakeTv(); time.sleep(9); shot(f'o-button{r}'); v.take(); t=texts(); print('   ',t[:12])
        if 'Continue on TV' not in t: sh('shell','input','tap',str(int(H*.5)),str(int(W*.5))); time.sleep(1); t=texts()
        ok('Continue on TV' in t,'The small button is there')
        d=[q for q in dump() if q[0]=='Continue on TV']
        if not d: v.close(); continue
        sh('shell','input','tap',str(d[0][1]),str(d[0][2])); time.sleep(3); g=v.take(); x=v.last; print('   ',{k:x.get(k) for k in('ItemIds','StartPositionTicks','MediaSourceId','AudioStreamIndex','SubtitleStreamIndex')}); ok('PlayNow' in g and sec(x.get('StartPositionTicks'))>5,f"TV told, from {sec(x.get('StartPositionTicks'))} s")
        t=texts(); ok('PlayerActivity' not in ' '.join(top()) and any('Connected to' in q for q in t),f'Player closed, remote open {top()} {t[:6]}'); shot(f'o-after{r}'); back(); time.sleep(2); ok('Connected to Living Room TV' not in texts(),'Back leaves the remote')
        if r==2:
            w=FakeTv('Bedroom TV','tv2'); time.sleep(12); tapon('Play on TV'); time.sleep(2); t=texts(); ok('Bedroom TV' in t,f'Asks which TV {t[-6:]}'); shot('o-which'); w.take(); tapon('Bedroom TV'); ok(w.take()==['PlayNow'],'the chosen one plays'); w.close()
        v.close(); time.sleep(3)
def ontv_tv():
    stop(); openapp(); s=tvs()[0]['Id']; p=lambda: tvs()[0]
    def st(): x=p(); return ((x.get('NowPlayingItem') or {}).get('Name'),sec((x.get('PlayState') or {}).get('PositionTicks')),(x.get('PlayState') or {}).get('AudioStreamIndex'),(x.get('PlayState') or {}).get('SubtitleStreamIndex'),(x.get('PlayState') or {}).get('IsPaused'))
    F=FILMID('Dual Film'); m=api(f'/Users/{UID}/Items/{F}'); ms=m['MediaSources'][0]; au=[q['Index'] for q in ms['MediaStreams'] if q['Type']=='Audio']; su=[q['Index'] for q in ms['MediaStreams'] if q['Type']=='Subtitle']; dur=sec(m['RunTimeTicks']); print('   film',dur,'s audio',au,'subs',su)
    for a in au[-1:]+au[:1]:
        pa(f"/Sessions/{s}/Playing?playCommand=PlayNow&itemIds={F}&startPositionTicks={dur//3*10**7}&mediaSourceId={ms['Id']}&audioStreamIndex={a}&subtitleStreamIndex={su[-1] if su else -1}"); time.sleep(16); q=st(); ok(q[0]=='Dual Film' and dur//3-2<=q[1]<=dur//3+20 and q[2]==a,f'Starts at {dur//3}, sound {a}: {q}'); shot(f'o-tv{a}')
    pa(f"/Sessions/{s}/Playing/Seek?seekPositionTicks={dur//2*10**7}"); time.sleep(3); q=st(); ok(abs(q[1]-dur//2)<6,f'Seek to {dur//2}: {q}')
    pst('Pause',2); q=st(); ok(q[4],f'Pause {q}'); pa(f"/Sessions/{s}/Playing/Seek?seekPositionTicks={dur//4*10**7}"); time.sleep(3); q=st(); ok(q[4] and abs(q[1]-dur//4)<4,f'Seek while paused {q}'); pst('Unpause',3); ok(not st()[4],'Goes on')
    G=FILMID('Local Film'); pa(f"/Sessions/{s}/Playing?playCommand=PlayNow&itemIds={G}&startPositionTicks={20*10**7}"); time.sleep(14); q=st(); ok(q[0]=='Local Film' and q[1]>=18,f'Another film instead {q}'); shot('o-tv2')
    pst('Stop',5); ok('PlayerActivity' not in ' '.join(top()) and not st()[0],f'Stop {top()} {st()}'); ok(len(tvs())==1,'Still offered')
def ontv(): (ontv_tv if TV else ontv_phone)()
def pill():
    panel9()
    for l in ('en','ml','de'):
        bc(l=l); notif('Local Film'); d=[x for x in dump() if x[0] in (LG[l].get('Play','Play'),LG[l].get('Resume','Resume'),'Play','Resume')]; print(l,d[:2]); sh('shell','input','tap',str(d[0][1]),str(d[0][2])); time.sleep(12)
        v=FakeTv(); time.sleep(9); shot(f'p-{l}-alone'); sh('shell','input','tap',str(int(H*.5)),str(int(W*.45))); time.sleep(1.5); shot(f'p-{l}'); 
        if l=='de':
            w=LG[l]['Continue on TV']; g=[x for x in dump() if x[0]==w]
            if not g: sh('shell','input','tap',str(int(H*.5)),str(int(W*.45))); time.sleep(1); g=[x for x in dump() if x[0]==w]
            v.take(); ok(bool(g),f'button {g}'); g and sh('shell','input','tap',str(g[0][1]),str(g[0][2])); time.sleep(3); ok('PlayNow' in v.take(),'tap sends it to the TV')
        v.close(); time.sleep(3)
    bc(l='en')
def liveserver():
    import http.server,threading,os
    os.makedirs('/tmp/live',exist_ok=True); d='/tmp/live'
    for n,(src,au) in dict(list({'a':('testsrc2=s=640x360:r=25','sine=440'),'b':('smptehdbars=s=640x360:r=25','sine=600'),'c':('testsrc=s=640x360:r=25','sine=800')}.items())[:1]).items():
        subprocess.Popen(f"ffmpeg -v error -re -f lavfi -i {src} -f lavfi -i {au} -f lavfi -i sine=200 -map 0 -map 1 -map 2 -c:v libx264 -preset ultrafast -g 50 -pix_fmt yuv420p -c:a aac -f hls -hls_time 2 -hls_list_size 6 -hls_flags delete_segments -var_stream_map \"v:0,agroup:x a:0,agroup:x,language:mal,default:yes a:1,agroup:x,language:eng\" -master_pl_name {n}.m3u8 {d}/{n}_%v.m3u8",shell=True)
    subprocess.run(f'ffmpeg -v error -y -f lavfi -i "color=0x2060d0:s=300x200" -frames:v 1 {d}/logo.png',shell=True)
    B='http://10.0.2.2:8120/'
    # 4 Mbps in one quality from a server that sends each piece at about 3.3 Mbps
    subprocess.Popen(f"ffmpeg -v error -re -f lavfi -i testsrc2=s=640x360:r=25 -f lavfi -i sine=440 -vf noise=alls=20:allf=t -c:v libx264 -preset ultrafast -b:v 4M -minrate 4M -maxrate 4M -bufsize 4M -x264-params nal-hrd=cbr -g 125 -pix_fmt yuv420p -c:a aac -f hls -hls_time 5 -hls_list_size 4 -hls_delete_threshold 4 -hls_flags delete_segments {d}/far.m3u8",shell=True)
    open(d+'/tor.m3u','w').write(f'#EXTM3U\n#EXTINF:-1 group-title="Music",Far Away\n{B}far/far.m3u8\n#EXTINF:-1 group-title="Music",Near\n{B}a.m3u8\n')
    open(d+'/jf.m3u','w').write('#EXTM3U\n#EXTINF:-1 tvg-id="k1" tvg-chno="7" tvg-name="Tuner One",Tuner One\nhttp://172.17.0.1:8120/plain\n#EXTINF:-1 tvg-id="k2" tvg-chno="8" tvg-name="Tuner Two",Tuner Two\nhttp://172.17.0.1:8120/ac3.ts\n')
    open(d+'/my.m3u','w').write('#EXTM3U\n'+''.join(f'#EXTINF:-1 tvg-id="x" tvg-logo="{l}"{x} group-title="{g}",{n}\n{o}{B}{u}\n' for n,g,l,x,o,u in [
        ('Kairali One, HD','Malayalam',B+'logo.png','','','a.m3u8'),('Needs Agent','Malayalam','',' http-user-agent="MyBox/1.0"','','ua/b.m3u8'),('Needs Referer','Malayalam','','','#EXTVLCOPT:http-referrer=http://ref.example/\n','ref/c.m3u8'),
        ('Gone Channel','Malayalam','','','','gone/x.m3u8'),('Plain Stream','Malayalam','','','','plain'),('Tamil One','Tamil',B+'logo.png','','','b.m3u8'),('Tamil Two','Tamil','','','','c.m3u8'),('No Group','','','','','a.m3u8')]))
    open(d+'/sat.m3u','w').write('#EXTM3U\n'+''.join(f'#EXTINF:-1 group-title="Sat",{n}\n{B}{u}\n' for n,u in (('Dolby','ac3.ts'),('Mpeg Two','m2.ts'),('Hls','a.m3u8'))))
    class S(http.server.BaseHTTPRequestHandler):
        def do_GET(s):
            p=s.path.split('?')[0]; LIVE['hits'].append((time.time(),p)); ua=s.headers.get('User-Agent') or ''
            if p.startswith('/TorviaLive/'):
                m=LIVE.get('torvia')
                if m is None: s.send_error(404); return
                b=json.dumps({'playlists':m}).encode() if p.endswith('/Playlists') else open(d+'/tor.m3u','rb').read()
                s.send_response(200); s.send_header('Content-Type','application/json'); s.send_header('Content-Length',str(len(b))); s.end_headers(); s.wfile.write(b); return
            if p.startswith('/far/'):
                f=d+'/'+os.path.basename(p)
                if not os.path.isfile(f): s.send_error(404); return
                b=open(f,'rb').read(); time.sleep(.3); s.send_response(200); s.send_header('Content-Length',str(len(b))); s.end_headers()
                try:
                    for i in range(0,len(b),21000): s.wfile.write(b[i:i+21000]); time.sleep(.05)
                except Exception: pass
                return
            if LIVE['down'] and p!='/my.m3u': s.send_error(503); return
            if p.startswith('/ua/'):
                if ua!='MyBox/1.0': s.send_error(403); return
                p=p[3:]
            if p.startswith('/ref/'):
                if s.headers.get('Referer')!='http://ref.example/': s.send_error(403); return
                p=p[4:]
            if p in('/plain','/m2.ts','/ac3.ts'):
                s.send_response(200); s.send_header('Content-Type','video/mp2t'); s.end_headers()
                LIVE['run']=LIVE.get('run',0)+1
                q=subprocess.Popen('ffmpeg -v error -re -f lavfi -i testsrc=s=720x576:r=25 -f lavfi -i sine=300 '+{'/plain':'-c:v libx264 -preset ultrafast -g 25 -pix_fmt yuv420p -c:a mp2','/m2.ts':'-c:v mpeg2video -b:v 4M -g 12 -flags +ilme+ildct -c:a mp2 -b:a 192k','/ac3.ts':'-c:v libx264 -preset ultrafast -g 25 -pix_fmt yuv420p -ac 2 -ar 48000 -c:a ac3'}[p]+' -f mpegts -',shell=True,stdout=subprocess.PIPE)
                try:
                    while True:
                        x=q.stdout.read1(8192)
                        if not x: break
                        s.wfile.write(x)
                except Exception: pass
                q.kill(); LIVE['run']-=1; return
            f=d+'/'+os.path.basename(p)
            if not os.path.isfile(f): s.send_error(404); return
            b=open(f,'rb').read(); s.send_response(200); s.send_header('Content-Length',str(len(b))); s.end_headers()
            try: s.wfile.write(b)
            except Exception: pass
        def log_message(s,*a): pass
    if not LIVE.get('on'): LIVE['on']=1; threading.Thread(target=http.server.ThreadingHTTPServer(('0.0.0.0',8120),S).serve_forever,daemon=True).start()
    time.sleep(8)
LIVE={'hits':[],'down':False}
def fed(name,sec=10,need=2):
    t=time.time(); time.sleep(sec); n=len([1 for a,p in LIVE['hits'] if a>t and p.endswith(name)]); return n>=need,n
def mid(): sh('shell','input','tap',str(int(max(W,H)*.5)),str(int(min(W,H)*.45))); time.sleep(1)
def lt():
    for _ in range(3):
        t=texts()
        if 'Next channel' in t: return t
        mid()
    return t
def hit(name):
    d=[x for x in dump() if x[0]==name]
    if not d: mid(); d=[x for x in dump() if x[0]==name]
    if d: sh('shell','input','tap',str(d[0][1]),str(d[0][2])); time.sleep(1.2); return True
    print('   !! no',name,texts()[:20]); return False
def field(l):
    d=[x for x in dump() if x[0]==l][0]; sh('shell','input','tap',str(int(W*.5)),str(d[2]+int(W*.1))); time.sleep(1.5)
def tile(): d=[x for x in dump() if x[0]=='Live TV'][0]; sh('shell','input','tap',str(d[1]),str(d[2]-int(W*.15)))
def two():
    tapon('Profile',last=True); time.sleep(2); tap('IPTV M3U',scroll=12); time.sleep(2); tapon('Make active'); time.sleep(3); tapon('Library',last=True); time.sleep(2); tile(); time.sleep(3); tapon('Malayalam'); time.sleep(2); tapon('Kairali One, HD'); time.sleep(8); lt(); hit('Audio'); t=texts(); ok('Malayalam' in t and 'English' in t,f'Two sounds {t[-6:]}'); shot('v-audio'); hit('English'); time.sleep(3); lt(); hit('Audio'); t=texts(); print('   ',t[-6:]); shot('v-audio2'); back(); back(); time.sleep(1)
    tapon('Profile',last=True); time.sleep(2); tap('IPTV M3U',scroll=12); time.sleep(2); tapon('Make active'); time.sleep(3); tapon('Library',last=True); time.sleep(2); tile(); time.sleep(3)
def live_phone():
    liveserver(); stop(); openapp(); tapon('Library',last=True); time.sleep(3); ok('Live TV' not in texts(),'No playlist: no Live TV'); 
    tapon('Profile',last=True); time.sleep(2); tap('IPTV M3U',scroll=12); time.sleep(2); t=texts(); ok('Add a playlist' in t,f'Settings page {t[:8]}'); shot('v-empty')
    tapon('Add a playlist'); time.sleep(1.5); shot('v-add'); field('M3U LINK'); typ('hello'); shot('v-typing'); tapon('Save'); time.sleep(2); t=texts(); ok("That isn't a link" in t,f'Not a link {t[-6:]}'); shot('v-wrong')
    tapon('Cancel'); tapon('Add a playlist'); field('M3U LINK'); typ('10.0.2.2:8120/my.m3u'); tapon('Save'); time.sleep(8); t=texts(); ok('Active' in t and 'my' in t,f'Added and active {t[:14]}'); shot('v-list')
    tapon('Library',last=True); time.sleep(3); t=texts(); ok('Live TV' in t and t.index('Live TV')<t.index('Favorites'),f'Live TV before Favorites {t[:12]}'); shot('v-library')
    v=FakeTv(); time.sleep(12); tapon('Profile',last=True); time.sleep(2); tap('IPTV M3U',scroll=12); time.sleep(2); tapon('my'); time.sleep(1.5); shot('v-sheet'); v.take(); tapon('Send to TV'); time.sleep(1); g=v.take(); ok(g==['SendString'] and v.args.get('PhoenixaPlaylist')=='http://10.0.2.2:8120/my.m3u' and v.args.get('PhoenixaPlaylistName')=='my',f'Sent to the TV {g} {v.args}'); v.close()
    tapon('Add a playlist'); field('M3U LINK'); typ('github.com/hansonds/Iptvphoenicx/blob/main/TVwoF.m3u'); field('NAME (IF YOU LIKE)'); typ('Real one'); tapon('Save'); time.sleep(12); t=texts(); ok('Real one' in t and 'Make active' in t and any(x.startswith('raw.github') for x in t),f'Second playlist {t}'); shot('v-two')
    tapon('Library',last=True); time.sleep(2); tile(); time.sleep(3); print('   ',texts()); shot('v-real'); two(); tapon('Movies (English)'); time.sleep(5); shot('v-reallogos'); d=[x for x in dump() if x[2]>H*.2 and x[2]<H*.8 and len(x[0])>5][:3]; print('   ',d)
    sh('shell','input','tap',str(d[0][1]),str(d[0][2]-60)); 
    for q in range(4): time.sleep(14); shot(f'v-r{q}'); print('   ',texts()[:8]); lt(); hit('Next channel')
    back(); back(); time.sleep(1)
    u,k=zed(); bc(ptok=k,pid=u,pname='zed'); stop(); openapp(); tapon('Profile',last=True) if 'Profile' in texts() else None; time.sleep(2); tapon('hanson') if 'zed' not in texts() else None; time.sleep(3); print('   who',texts()[:8]); who(1); time.sleep(8); print('   user',texts()[-8:]); tapon('Library',last=True); time.sleep(3); ok('Live TV' in texts(),'Another profile sees it too')
    tapon('Profile',last=True); time.sleep(2); tap('IPTV M3U',scroll=12); time.sleep(2); tapon('Active'); time.sleep(1.5); ok('Active' not in texts(),'Turned off'); tapon('Library',last=True); time.sleep(2); ok('Live TV' not in texts(),'Gone from the Library')
def live_tv():
    liveserver(); stop(); openapp(); s=tvs()[0]['Id']; ok('Live TV' not in texts(),'No playlist: not in the menu')
    pa(f'/Sessions/{s}/Command',{'Name':'SendString','Arguments':{'String':'','PhoenixaPlaylist':'http://10.0.2.2:8120/my.m3u','PhoenixaPlaylistName':'My list'}}); time.sleep(3); shot('v-toast'); time.sleep(3); t=texts(); ok('Live TV' in t and t.index('Library')<t.index('Live TV')<t.index('Search'),f'Arrived from the phone: in the menu after Library {t[:8]}')
    for l in ('en','ml','ta','te','fr','de','ar'):
        bc(l=l); cmd('GoHome',4); shot('v-nav-'+l)
        for _ in range(4): cmd('MoveUp',.3)
        cmd('MoveRight'); cmd('Select',3); shot('v-nal-'+l)
    bc(l='en')
def xx():
    for l in ('ml','de','ar'): bc(l=l); cmd('GoHome',3); shot('v-nav-'+l)
    bc(l='en')
def livetv():
    try: (live_tv if TV else live_phone)()
    finally: subprocess.run(['pkill','-9','ffmpeg'])
def sat():
    liveserver(); stop(); openapp()
    try:
        if TV: pa(f"/Sessions/{tvs()[0]['Id']}/Command",{'Name':'SendString','Arguments':{'String':'','PhoenixaPlaylist':'http://10.0.2.2:8120/sat.m3u','PhoenixaPlaylistName':'Sat'}}); time.sleep(6); cmd('GoHome',3); [cmd('MoveUp') for _ in range(4)]; [cmd('MoveLeft') for _ in range(6)]; [cmd('MoveRight') for _ in range(6) if 'Live TV' not in (focused() or [])]; print('   on',focused()); cmd('Select',4); cmd('MoveDown'); print('   on',focused()); cmd('Select',4); print('   on',texts()[:12],focused()); cmd('Select',3)
        else: tapon('Profile',last=True); time.sleep(2); tap('IPTV M3U',scroll=12); time.sleep(2); tapon('Add a playlist'); field('M3U LINK'); typ('10.0.2.2:8120/sat.m3u'); tapon('Save'); time.sleep(8); tapon('Library',last=True); time.sleep(2); tile(); time.sleep(3); tapon('Sat',last=True); time.sleep(3); tapon('Dolby')
        time.sleep(16)
        for n in ('Dolby','Mpeg Two','Hls'):
            shot('w-'+n[:4]); print('   ',top()); 
            if TV: key(82); time.sleep(2.5)
            else: lt(); hit('Info'); time.sleep(2)
            a=texts(); time.sleep(3); b=texts(); shot('w-'+n[:4]+'-info'); g=lambda t:[int(re.search(r'shown: (\d+)',x).group(1)) for x in t if 'Pictures shown' in x]; print('   ',[x for x in b if '·' in x or ':' in x]); ok(n in ' '.join(b) and g(a) and g(b) and g(b)[0]>g(a)[0]+20,f'{n}: pictures move {g(a)} {g(b)}')
            print('   sound',len(sounds()))
            if n=='Dolby': print('\n'.join('LOG '+l[:200] for l in sh('logcat','-d','-v','time','-s','PXLOG:*','AudioTrack:*').splitlines()[:60]))
            sh('logcat','-c')
            if TV: key(82); time.sleep(.5); key(20)
            else: hit('Info'); lt(); hit('Next channel')
            time.sleep(14)
    finally: subprocess.run(['pkill','-9','ffmpeg']); leave(); stop()
def shownpics():
    if TV: key(82); time.sleep(2)
    else: lt(); hit('Info'); time.sleep(2)
    def g():
        for _ in range(4):
            t=texts(); m=[x for x in t if 'Pictures shown' in x]
            if m: return int(re.search(r'shown: (\d+)',m[0]).group(1)),t
        return 0,texts()
    a,_=g(); t0=time.time(); time.sleep(60); b,t=g(); dt=time.time()-t0
    print('   ',[x for x in t if '·' in x or ':' in x]); 
    if TV: key(82)
    else: hit('Info')
    return (b-a)/dt/25
def golive():
    if TV: cmd('GoHome',3); [cmd('MoveUp') for _ in range(4)]; [cmd('MoveLeft') for _ in range(6)]; [cmd('MoveRight') for _ in range(6) if 'Live TV' not in (focused() or [])]; cmd('Select',4)
    else: tapon('Library',last=True); time.sleep(2); tile(); time.sleep(4)
def haslive():
    if TV: cmd('GoHome',4)
    else: tapon('Library',last=True); time.sleep(3)
    return 'Live TV' in texts()
def oldfar():
    try:
        liveserver(); setapp('OLD 163','old.apk'); signin(NEWSRV); openapp(); pa(f"/Sessions/{tvs()[0]['Id']}/Command",{'Name':'SendString','Arguments':{'String':'','PhoenixaPlaylist':'http://10.0.2.2:8120/tor.m3u','PhoenixaPlaylistName':'Far'}}); time.sleep(6)
        golive(); cmd('MoveDown'); cmd('Select',4); cmd('Select',3); time.sleep(40); print('  PASS control, build 163 on the same slow server: %.2f of the pictures'%shownpics())
    finally: subprocess.run(['pkill','-9','ffmpeg']); leave(); stop()
def server3():
    try:
        liveserver(); LIVE['torvia']=[]; stop(); openapp(); time.sleep(5); ok(not haslive(),'Nothing on the server: no Live TV')
        LIVE['torvia']=[{'id':'p1','name':'Family TV'}]; stop(); openapp(); time.sleep(6); ok(haslive(),'Shared in Torvia: Live TV there by itself'); golive(); t=texts(); ok(any('Family TV' in x for x in t) and 'Music' in t,f'Its groups {t}'); shot('y-shared')
        if TV: cmd('MoveDown'); cmd('Select',4); cmd('Select',3)
        else: tapon('Music'); time.sleep(3); tapon('Far Away')
        time.sleep(40); shot('y-far'); r=shownpics(); ok(r>.93,f'A server slower than the channel for each piece: {r:.2f} of the pictures'); 
        key(4); time.sleep(2); 
        if 'LivePlayer' in ' '.join(top()): key(4)
        time.sleep(2)
        print('   tuner',str(api('/LiveTv/TunerHosts','POST',{'Type':'m3u','Url':'http://172.17.0.1:8120/jf.m3u','FriendlyName':'t','AllowHWTranscoding':False,'EnableStreamLooping':False}))[:300])
        for x in api('/ScheduledTasks'):
            if x['Key']=='RefreshGuide': api('/ScheduledTasks/Running/'+x['Id'],'POST')
        for _ in range(12):
            time.sleep(5); c=api(f'/LiveTv/Channels?userId={UID}')
            if c['TotalRecordCount']: break
        print('   channels',str(c)[:500])
        stop(); openapp(); time.sleep(6); golive(); t=texts(); ok("Server's Live TV" in t and 'Family TV' in t,f'Two places: a chip for each {t}'); shot('y-two')
        if TV:
            for m in ('MoveDown','MoveRight','MoveUp','MoveRight'):
                cmd(m,1); print('   on',m,focused())
                if "Server's Live TV" in (focused() or []): break
            cmd('Select',5); shot('y-jf'); cmd('MoveDown',1); print('   on',focused()); cmd('Select',4); shot('y-jf2'); print('   on',focused()); cmd('Select',3)
        else: tapon("Server's Live TV"); time.sleep(5); shot('y-jf'); tapon('All channels'); time.sleep(3); shot('y-jf2'); d=[x for x in dump() if 'Tuner One' in x[0]]; print('   ',d); sh('shell','input','tap',str(d[0][1]),str(d[0][2]-60))
        time.sleep(25); shot('y-jfplay'); r=shownpics(); ok(r>.8,f"The server's own channel plays: {r:.2f} of the pictures"); n=api('/Sessions'); print('   ',[(x.get('NowPlayingItem') or {}).get('Name') for x in n])
        key(4); time.sleep(2)
        if 'LivePlayer' in ' '.join(top()): key(4)
        time.sleep(6); n=[(x.get('NowPlayingItem') or {}).get('Name') for x in api('/Sessions')]; ok(not any(n),f'Channel freed on the server {n}')
        LIVE['torvia']=[]; api('/LiveTv/TunerHosts?id='+api('/System/Configuration/livetv')['TunerHosts'][0]['Id'],'DELETE'); key(3); time.sleep(3); front(); time.sleep(12); ok('Family TV' not in ' '.join(texts()),f'Switched off in Torvia: gone after coming back {texts()[:9]}'); shot('y-gone')
    finally: subprocess.run(['pkill','-9','ffmpeg']); leave(); stop()
def lit():
    open('/tmp/s.png','wb').write(sh('exec-out','screencap','-p',b=True)); r=subprocess.run('ffprobe -v error -show_entries stream=width,height -of csv=p=0 /tmp/s.png',shell=True,capture_output=True).stdout.decode().strip().split(','); w,h=int(r[0]),int(r[1])
    d=subprocess.run('ffmpeg -v error -i /tmp/s.png -f rawvideo -pix_fmt gray -',shell=True,capture_output=True).stdout
    ys=[y for y in range(h) if sum(1 for v in d[y*w:(y+1)*w:4] if v>30)>12]; xs=[x for x in range(0,w,2) if sum(1 for v in d[x::w*4] if v>30)>8]
    return (xs[0],ys[0],xs[-1]+2,ys[-1]+1,w,h) if xs and ys else None
def size(name):
    b=lit(); shot(name); r=(b[2]-b[0])/(b[3]-b[1]); print('   ',name,b,'shape %.2f'%r,pos()); return b,r
def bars1():
    start('Zboxq'); b,r=size('b-title'); time.sleep(16); b,r=size('b-box'); full=b[2]-b[0]>b[4]*.985 or b[3]-b[1]>b[5]*.985; ok(full and abs(r-1440/620)<.05,'Black all around: large now, reaches the edge, nothing stretched or cut')
    if TV: key(82); time.sleep(2); print('   ',texts()); tapon('Screen size'); time.sleep(1); print('   ',[x for x in texts() if 'size' in x.lower() or 'screen' in x.lower()]); shot('b-quick'); key(4); time.sleep(6)
    else:
        for k in range(3): mid() if 'Screen size' not in texts() else None; hit('Screen size'); shot(f'b-mode{k}')
        time.sleep(6); b,r=size('b-manual'); ok(b[2]-b[0]<b[4]*.9 and b[3]-b[1]<b[5]*.9,'By hand: with its black bars, as before'); hit('Screen size'); time.sleep(6)
        b,r=size('b-again')
    p=pos() or 60; time.sleep(max(1,92-p)); b,r=size('b-text'); print('    a text written in the lower bar: it must be on the screen')
    stop(); openapp(); start('Zboxq'); b,r=size('b-known')
def bars2():
    start('Zwideq'); time.sleep(16); b,r=size('b-wide'); ok(b[2]-b[0]>b[4]*.985 and abs(r-1920/804)<.06 or b[3]-b[1]>b[5]*.985,'Wide film in a 16:9 file: touches the sides')
    start('Zoldq'); time.sleep(16); b,r=size('b-old'); ok(b[3]-b[1]>b[5]*.985 and abs(r-4/3)<.04,'4:3 film: full height, black left and right only')
    start('Local Film'); time.sleep(10); b,r=size('b-local'); ok(b[3]-b[1]>b[5]*.985,'Ordinary film as before'); leave()
def picsub():
    print('\n'.join('LOG '+l[-260:] for l in sh('logcat','-d','-s','PXBAR:*').splitlines()[-90:])); sh('logcat','-c')
    api('/UserItems/'+film('Zboxq')+'/UserData?userId='+UID,'POST',{'PlaybackPositionTicks':0,'Played':False}); start('Zboxq'); time.sleep(12); panel(); pick('Unknown language'); time.sleep(1); back() if TV or 'Second subtitle' in texts() else None; resume(); time.sleep(6)
    for k in range(4): size(f'b-ps{k}'); time.sleep(1.5)
    leave()
def missing():
    P='/Plugins/d793e3f9364f46409ebb7c807bfcb90e/Configuration'
    print('   plugins',[(x['Name'],x['Version'],x['Status']) for x in api('/Plugins') if 'orvia' in x['Name']]); c0=api(P); print('   ',{k:v for k,v in c0.items() if k.startswith('Fill')})
    dash(); section('Torvia'); time.sleep(4)
    for _ in range(6):
        d=[x for x in dump() if x[0]=='Library & playback' and x[2]<H*.4]
        if d: sh('shell','input','tap',str(d[0][1]),str(d[0][2])); break
        y=[x for x in dump() if x[0] in('Overview','Live TV','Search & Add','Notifications')]; y=y[-1][2]; swipe(W*.85,y,W*.25,y)
    time.sleep(4)
    for _ in range(14):
        if 'Look for the titles you have' in texts(): break
        swipe(W*.97,H*.75,W*.97,H*.4)
    t=texts(); ok(all(x in t for x in('Trailers','Posters','Backdrops','Logos')),f'Shown {t}'); shot('m-1')
    swipe(W*.97,H*.7,W*.97,H*.5); tap('Posters'); time.sleep(2); tap('Look for the titles you have'); time.sleep(1.5); ok('Save your changes first.' in ' '.join(texts()),'Asks to save first'); shot('m-2')
    tap('Save settings',scroll=6); time.sleep(5); c=api(P); ok(c['FillPosters'] and c['FillTrailers'] and not c['FillLogos'] and all(c0[k]==c[k] for k in c0 if k!='FillPosters'),f"Saved, nothing else changed {[k for k in c0 if c0[k]!=c.get(k)]}")
    for _ in range(4):
        if 'Look for the titles you have' in texts(): break
        swipe(W*.97,H*.4,W*.97,H*.6)
    swipe(W*.97,H*.7,W*.97,H*.45); tap('Look for the titles you have'); time.sleep(2.5); t=' '.join(texts()); ok('Started. With many' in t,'Started'); print('   server log',[l[-170:] for l in subprocess.run('docker logs jf 2>&1 | grep -i "torvia\\|missing\\|tmdb\\|refresh" | tail -8',shell=True,capture_output=True,text=True).stdout.splitlines()]); shot('m-3'); bc(l='ml'); time.sleep(3); shot('m-ml'); bc(l='auto')
def dashlive():
    try:
        liveserver(); print('   plugins',[(x['Name'],x['Version'],x['Status']) for x in api('/Plugins') if 'orvia' in x['Name']]); dash(); section('Torvia'); time.sleep(4); section('Live TV') if TV else None
        if not TV:
            for _ in range(6):
                d=[x for x in dump() if x[0]=='Live TV' and x[2]<H*.4]
                if d: sh('shell','input','tap',str(d[0][1]),str(d[0][2])); break
                y=[x for x in dump() if x[0] in('Overview','Library & playback','Search & Add','Notifications')]; y=y[-1][2]; swipe(W*.85,y,W*.25,y)
        time.sleep(3); shot('d-live'); print('   ',texts()[:30])
        d=[x for x in dump() if x[0]=='NAME'][0]; sh('shell','input','tap',str(int(W*(.6 if TV else .5))),str(d[2]+int(H*(.05 if TV else .03)))); time.sleep(1.5); typ('Family TV'); shot('d-typing')
        if TV: key(4)
        d=[x for x in dump() if x[0]=='M3U LINK'][0]; sh('shell','input','tap',str(int(W*(.6 if TV else .5))),str(d[2]+int(H*(.05 if TV else .03)))); time.sleep(1.5); typ('http://172.17.0.1:8120/tor.m3u'); key(4); time.sleep(1); shot('d-typed'); t=texts(); ok('Switched on' in t,f'Filled in {t[:24]}')
        tap('Check'); time.sleep(4); t=texts(); ok(any('2 channels' in x for x in t),'Checked: 2 channels'); shot('d-check')
        tap('Every user on this server',scroll=8); time.sleep(1); shot('d-users'); tap('Save settings'); time.sleep(5); c=api('/Plugins/d793e3f9364f46409ebb7c807bfcb90e/Configuration'); print('   ',c['LivePlaylists'],c['LiveAllowAllUsers']); ok(c['LivePlaylists']==[{'Name':'Family TV','Url':'http://172.17.0.1:8120/tor.m3u','Enabled':True}] and c['LiveAllowAllUsers'],'Saved on the server'); shot('d-saved')
        stop(); openapp(); time.sleep(6); ok(haslive(),'Live TV is there'); golive(); t=texts(); ok(any('Family TV' in x for x in t) and 'Music' in t,f'From the real Torvia {t}')
    finally: subprocess.run(['pkill','-9','ffmpeg']); leave(); stop()
def cont():
    v=FakeTv(); time.sleep(10); start('Local Film'); time.sleep(4); t=texts(); print('   ',t[:8]); ok('Continue on TV' not in t and 'Subtitles' not in t,'Hidden by itself with the others')
    c=lambda: sh('shell','input','tap',str(int(max(W,H)*.5)),str(int(min(W,H)*.33)))
    time.sleep(8); c(); time.sleep(1.2); shot('k-on'); c(); time.sleep(1.2); shot('k-off'); c(); time.sleep(1.2); shot('k-on2'); time.sleep(7); shot('k-auto'); v.close(); leave()
def navbar():
    try:
        liveserver(); sh('shell','wm','density','480'); stop(); openapp(); ok(texts().count('Live TV')==0,'No channels: not in the bar'); tapon('Profile',last=True); time.sleep(2); tap('IPTV M3U',scroll=12); time.sleep(2); tapon('Add a playlist'); field('M3U LINK'); typ('10.0.2.2:8120/my.m3u'); tapon('Save'); time.sleep(8)
        tapon('Home',last=True); time.sleep(3); t=texts(); ok('Live TV' in t,f'In the bar {t[-14:]}'); shot('n-home'); tapon('Live TV',last=True); time.sleep(4); t=texts(); ok('Malayalam' in t,'Opens the channels'); shot('n-live'); print('   ',[(x[0],x[3]) for x in dump() if x[2]>H*.88])
        for l in 'ml hi ta te kn ar de fr it es pt zh ja'.split(): bc(l=l); time.sleep(1.5); shot('n-'+l)
        bc(l='en'); sh('shell','wm','density','540'); time.sleep(6); shot('n-small'); bc(l='ta'); time.sleep(2); shot('n-smallta'); bc(l='auto')
    finally: sh('shell','wm','density','reset'); subprocess.run(['pkill','-9','ffmpeg']); stop()
def last():
    try:
        liveserver(); stop(); openapp()
        if TV: pa(f"/Sessions/{tvs()[0]['Id']}/Command",{'Name':'SendString','Arguments':{'String':'','PhoenixaPlaylist':'http://10.0.2.2:8120/sat.m3u','PhoenixaPlaylistName':'Sat'}}); time.sleep(6)
        else: tapon('Profile',last=True); time.sleep(2); tap('IPTV M3U',scroll=12); time.sleep(2); tapon('Add a playlist'); field('M3U LINK'); typ('10.0.2.2:8120/sat.m3u'); tapon('Save'); time.sleep(8); tapon('Library',last=True); time.sleep(3); t=texts(); ok(t.count('Live TV')<=2 and 'Favorites' in t,f'Live TV only in the bar {t}'); shot('u-lib')
        if TV: golive(); cmd('MoveDown'); cmd('Select',4); cmd('Select',3)
        else: tapon('Live TV',last=True); time.sleep(3); tapon('Sat',last=True); time.sleep(3); tapon('Dolby')
        time.sleep(14); key(167) if TV else (lt(),hit('Next channel')); time.sleep(14); shot('u-m2'); r=shownpics(); ok(r>.3,f'MPEG-2, decoded by the packed library: {r:.2f}')
        print('   ',sh('shell','dumpsys','package',PKG).count('extractNativeLibs'),sh('shell','ls -l $(dirname $(pm path '+PKG+' | cut -d: -f2))/lib/*'))
    finally: subprocess.run(['pkill','-9','ffmpeg']); leave(); stop()
def trml():
    leave(); stop(); openapp(); bc(l='ml'); time.sleep(2)
    tap(L('ml','Profile')) if not TV else (tap(L('ml','Profile'))); time.sleep(3); tap(L('ml','Direct play only'),scroll=8); time.sleep(1); shot('c-set')
    start('Zoddq'); time.sleep(20); print('   how',[s.get('PlayState',{}).get('PlayMethod') for s in api('/Sessions') if s.get('NowPlayingItem')])
    if TV: key(82); time.sleep(2); t=texts(); print('   quick',t[-8:]); tapon(L('ml','Audio'),last=True)
    else: mid(); hit(L('ml','Audio')) or hit(L('ml','Audio'))
    time.sleep(2); t=texts(); shot('c-audio'); n=[x for x in t if any(q in x for q in ('Tamil','Hindi','തമി','ഹിന്'))]; ok(len(n)>=2,f'Converted film, Malayalam: both sounds listed {n} {t[-8:]}')
    back(); leave(); stop(); openapp(); bc(l='en'); time.sleep(2); tap('Profile'); time.sleep(3); tap('Direct play only',scroll=8)
def zap():
    try:
        liveserver(); api('/LiveTv/TunerHosts','POST',{'Type':'m3u','Url':'http://172.17.0.1:8120/jf.m3u','FriendlyName':'t','AllowHWTranscoding':False,'EnableStreamLooping':False}); [api('/ScheduledTasks/Running/'+x['Id'],'POST') for x in api('/ScheduledTasks') if x['Key']=='RefreshGuide']
        for _ in range(14):
            time.sleep(5)
            if api(f'/LiveTv/Channels?userId={UID}')['TotalRecordCount']>1: break
        stop(); openapp(); time.sleep(6); golive() if TV else (tapon('Live TV',last=True),time.sleep(4)); t=texts(); print('   ',t)
        if TV: cmd('MoveDown'); cmd('Select',4); cmd('Select',3)
        else: tapon('All channels'); time.sleep(3); d=[x for x in dump() if 'Tuner One' in x[0]]; sh('shell','input','tap',str(d[0][1]),str(d[0][2]-60)); time.sleep(3)
        time.sleep(12); print('   running',LIVE.get('run'))
        for _ in range(7): sh('shell','input','keyevent','166'); time.sleep(.75)
        time.sleep(14); shot('c-zap'); print('   on',texts()[:7]); r=shownpics(); ok(r>.7,f'After quick changes it plays: {r:.2f}'); print('   running',LIVE.get('run')); ok(LIVE.get('run',9)<=2,'Only what is watched is still tuned in')
        key(4); time.sleep(2)
        if 'LivePlayer' in ' '.join(top()): key(4)
        time.sleep(25); ok(LIVE.get('run',9)==0,f"Everything let go after leaving: {LIVE.get('run')}")
    finally: subprocess.run(['pkill','-9','ffmpeg']); leave(); stop()
def clean():
    D='/data/data/'+PKG
    def r(c): return sh('shell',c)
    openapp(); print('   root',sh('root')); time.sleep(6); print('   id',r('id')[:60]); stop(); openapp(); time.sleep(25); stop()
    uid=r(f"stat -c %u {D}/cache").strip(); print('   cache',r(f'ls -la {D}/cache {D}/files'),r(f'cat {D}/shared_prefs/cleanup.xml'))
    r(f'rm -f {D}/shared_prefs/cleanup.xml'); a=r(f'cat {D}/cache/images/journal'); L=a.split('\n'); real=[l.split(' ')[1] for l in L[5:] if l.startswith('CLEAN')]; print('   pictures',len(real))
    fake=['%064x'%(0xabc000+k) for k in range(45)]; L[5:5]=['CLEAN %s 1 3145728'%k for k in fake]; open('/tmp/j','w').write('\n'.join(L)); sh('push','/tmp/j','/data/local/tmp/j')
    open('/tmp/mk.sh','w').write(f"""cd {D}/cache; cat /data/local/tmp/j > images/journal
for k in {' '.join(fake)}; do dd if=/dev/zero of=images/$k.1 bs=1048576 count=3 2>/dev/null; echo > images/$k.0; done
echo x > images/stray.0; touch -d '2026-01-01 00:00:00' images/stray.0
echo x > old.tmp; touch -d '2026-01-01 00:00:00' old.tmp; echo x > new.tmp
mkdir -p downloads/orphan downloads/kept ../files/downloads; echo v > downloads/orphan/video.mkv; echo v > downloads/kept/video.mkv; touch -d '2026-01-01 00:00:00' downloads/orphan downloads/kept downloads/kept/video.mkv
echo '[{{"id":"kept","name":"Kept","type":"Movie","state":"done","videoFile":"video.mkv","profileKey":"x"}}]' > ../files/downloads/index.json
chown -R {uid}:{uid} . ../files; restorecon -R . ../files; du -sk images; ls images | wc -l
"""); sh('push','/tmp/mk.sh','/data/local/tmp/mk.sh'); print('   before',r('sh /data/local/tmp/mk.sh'))
    openapp(); time.sleep(16); shot('q-home'); print('   after',r(f'du -sk {D}/cache/images; ls {D}/cache {D}/cache/downloads'))
    have=r(f'ls {D}/cache/images').split(); left=[k for k in fake if k+'.1' in have]; ok(0<len(left)<36 and fake[-1] in left and fake[0] not in left,f'Oldest pictures went, {len(left)} of 45 left'); ok(all(k+'.1' in have for k in real),'The pictures seen last stay'); ok('stray.0' not in have,'Stray picture gone')
    c=r(f'ls {D}/cache').split(); ok('old.tmp' not in c and 'new.tmp' in c,'Old temporary file gone, a new one stays'); d=r(f'ls {D}/cache/downloads').split(); ok('kept' in d and 'orphan' not in d,f'Download kept, leftover folder gone {d}')
    r(f'touch -d "2026-01-01 00:00:00" {D}/cache/new.tmp'); stop(); openapp(); time.sleep(14); ok('new.tmp' in r(f'ls {D}/cache'),'A second time the same day: nothing is done'); t=texts(); ok('Recently Added · Movies' in t,'Home as before')
def st(n):
    r=subprocess.run('timeout 8 adb devices | tail -n +2; ps aux | grep -c [q]emu-system; free -m | sed -n 2p; timeout 8 adb shell pidof system_server '+PKG+'; timeout 8 adb shell cat /proc/meminfo | head -3',shell=True,capture_output=True,stdin=subprocess.DEVNULL).stdout.decode().split('\n'); print('   @',n,time.strftime('%X'),r)
def tiles():
    try:
        st('start')
        liveserver(); import glob; m=sorted(glob.glob('/tmp/**/my.m3u',recursive=True)+glob.glob('./**/my.m3u',recursive=True)); d=os.path.dirname(m[0])
        G='Malayalam|Tamil|Music (Bollywood)|Music (English)|Sports|Infotainment|Kids|Anime|Telugu|Kannada|Hindi|Movies (English)|News (English)|German News|German Movies|Fashion|English|Bengali|Devotional|Regional'.split('|')
        open(d+'/grp.m3u','w').write('#EXTM3U\n'+''.join(f'#EXTINF:-1 group-title="{g}",{g} {k}\nhttp://10.0.2.2:8120/a.m3u8?{g[:3]}{k}{n}\n' for n,g in enumerate(G) for k in range(3+n)))
        stop(); openapp()
        if TV:
            pa(f"/Sessions/{tvs()[0]['Id']}/Command",{'Name':'SendString','Arguments':{'String':'','PhoenixaPlaylist':'http://10.0.2.2:8120/grp.m3u','PhoenixaPlaylistName':'SouthIndian'}}); time.sleep(6); golive(); shot('t-1'); cmd('MoveDown'); time.sleep(1); shot('t-2'); [cmd('MoveDown') for _ in range(2)]; time.sleep(1); shot('t-3')
        else:
            st('open'); sh('shell','wm','density','480'); time.sleep(5); st('density'); tapon('Profile',last=True); time.sleep(2); tap('IPTV M3U',scroll=12); time.sleep(2); tapon('Add a playlist'); field('M3U LINK'); typ('10.0.2.2:8120/grp.m3u'); tapon('Save'); time.sleep(8); st('saved'); tapon('Live TV',last=True); time.sleep(4); st('live'); shot('t-1'); st('shot'); swipe(W/2,H*.7,W/2,H*.45); time.sleep(2); shot('t-2'); swipe(W/2,H*.8,W/2,H*.2); time.sleep(2); shot('t-3'); st('scrolled')
            for l in 'ml ta fr ja'.split(): bc(l=l); time.sleep(1.5); shot('n-'+l); st(l)
            bc(l='en'); time.sleep(3); print('   ',texts()[:4],top()); tapon('Library',last=True); time.sleep(3); shot('t-lib'); tapon('Live TV',last=True); time.sleep(2); [swipe(W/2,H*.8,W/2,H*.2) or swipe(W/2,H*.2,W/2,H*.8) for _ in range(8)]; print('    after scrolling',texts()[:5])
        ok('SouthIndian' in ' '.join(texts()) or not TV,'tiles shown')
    finally: sh('shell','wm','density','reset'); subprocess.run(['pkill','-9','ffmpeg']); stop()
def tilesold():
    setapp('OLD 169','old.apk'); signin(NEWSRV); openapp(); tiles()
def seasons():
    for f in (server3,): print('##',f.__name__); T(f)
    c=sh('logcat','-d','-s','AndroidRuntime:E'); ok('FATAL' not in c,f'No crash {c[-600:]}')
def new3():
    views(True)
    setapp('APP',APK); signin(NEWSRV); openapp(); T(seasons)
def sizes():
    start('Zpicq'); first('German'); panel(); pick('Appearance'); pick('Move and resize')
    if TV: key(*[22]*5); key(*[19]*4); key(23)
    else:
        for _ in range(4): tap('A +')
        g=subs()['de'][1]; x=(g[0]+g[2])//2; y=(g[1]+g[3])//2; swipe(x,y,x,y-150,900); tap('Done')
    def box():
        for _ in range(6):
            pause(); key(4); time.sleep(1); s=subs()
            if 'de' in s and s['de'][0]%2==0: return s['de'][1]
            resume(); time.sleep(2.5)
    a=box(); shot('size_wide'); start('Ztallq'); first('German'); b=box(); shot('size_tall'); print('  ',a,b); ok(a and b and abs(a[1]-b[1])<6 and abs((a[3]-a[1])-(b[3]-b[1]))<4,'set once: same size and place in a film of another shape')
    panel(); pick('Appearance'); pick('Back to normal'); leave()
def bars():
    t=sh('shell','dumpsys','window','windows'); i=t.find('NavigationBar'); b=t[i:i+6000]; return 'isVisible=true' in b.split('Window #')[0]
def home(): sh('shell','input','swipe',str(cw()//2),str(ch()-4),str(cw()//2),str(ch()//2),'180'); time.sleep(3)
def cw(): return W if not land() else H
def ch(): return H if not land() else W
def land():
    m=re.search(r'mCurrentRotation=(?:ROTATION_)?(\d+)',sh('shell','dumpsys','window','displays')) or re.search(r'rotation=(\d)',sh('shell','dumpsys','window','displays')); return bool(m and m.group(1) in('1','3','90','270'))
def infront(): return PKG in ' '.join(top())
def gesture():
    if TV: return
    leave(); stop(); print(sh('shell','cmd','overlay','enable','com.android.internal.systemui.navbar.gestural')); time.sleep(8); print('   mode',sh('shell','settings','get','secure','navigation_mode').strip())
    openapp(); shot('bar_home'); ok(infront() and bars(),f'the swipe bar is on the screen {top()}'); home(); ok(not infront(),f'one swipe up leaves the app {top()}')
    openapp(); tap('Library'); time.sleep(4); shot('bar_library'); 
    start('Ztallq'); resume(); time.sleep(9); shot('player_plain'); ok(not bars(),'film only: no bar'); sh('shell','input','tap',str(cw()//2),str(int(ch()*.35))); time.sleep(1.5); shot('player_buttons'); ok(bars(),'with the buttons: the bar is there'); home(); time.sleep(2); shot('player_left'); ok(playing(),'still playing in the small window'); print('  ',top(),'pip' , 'pinned' in sh('shell','dumpsys','activity','activities'))
    stop(); print(sh('shell','cmd','overlay','enable','com.android.internal.systemui.navbar.threebutton')); time.sleep(6); openapp(); shot('buttons_home'); ok(not bars(),'phone with buttons: full screen as before')
api('/Library/Refresh','POST')
for q in range(40):
    FILMS={re.split(r' \(|\.2019',os.path.basename(x['Path']))[0]:x['Id'] for x in api(f'/Users/{UID}/Items?Recursive=true&IncludeItemTypes=Movie&Fields=Path')['Items']}
    EPS=[x['Id'] for x in sorted(api(f'/Users/{UID}/Items?Recursive=true&IncludeItemTypes=Episode&Fields=Path')['Items'],key=lambda x:x['Path'])]
    if len([f for f in FILMS if f[0]=='Z'])>=2 and len(EPS)>=3: break
    time.sleep(6)
print(FILMS,len(EPS)); time.sleep(20)
print({t:[(s.get('Language'),s.get('Codec'),s.get('IsTextSubtitleStream')) for s in api(f'/Items/{i}?userId={UID}')['MediaStreams'] if s['Type']=='Subtitle'] for t,i in FILMS.items() if t[0]=='Z'})
def ud(i): return (0,False)
setapp('NEW',APK); signin(NEWSRV); openapp()
for f in (sbtn,): print('##',f.__name__); T(f)
print('CRASHES'); print(subprocess.run("timeout 40 adb logcat -d | grep -E 'FATAL EXCEPTION|PlaybackException' -A12 | grep -v FA | head -60",shell=True,capture_output=True).stdout.decode()); print('alive',alive()); print(open('/tmp/mock.log').read()[-600:])
