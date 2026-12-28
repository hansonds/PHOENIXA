import urllib.request,urllib.parse,time,re,sys,subprocess
UA='Mozilla/5.0 (Linux; Android 11) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36'
def get(u):
    t=time.time(); r=urllib.request.urlopen(urllib.request.Request(u,headers={'User-Agent':UA}),timeout=20); a=time.time()-t; b=r.read(); return r.geturl(),b,a,time.time()-t,dict(r.headers)
def look(u,secs):
    print('=====',u); u,b,_,_,h=get(u); s=b.decode('utf8','replace'); print(s[:1500]); print({k:v for k,v in h.items() if k.lower() in('server','cache-control','content-type','date')})
    if '#EXT-X-STREAM-INF' in s: u=urllib.parse.urljoin(u,[l for l in s.split('\n') if l.strip() and l[0]!='#'][-1].strip()); print('->',u)
    seen={}; T=time.time(); last=None; 
    while time.time()-T<secs:
        try: uu,b,a,d,h=get(u)
        except Exception as e: print(f'{time.time()-T:6.1f} LIST FAIL',e); time.sleep(1); continue
        s=b.decode('utf8','replace'); m=re.search(r'MEDIA-SEQUENCE:(\d+)',s); q=int(m.group(1)) if m else None; durs=[float(x) for x in re.findall(r'EXTINF:([\d.]+)',s)]; segs=[l.strip() for l in s.split('\n') if l.strip() and l[0]!='#']; tag=(q,len(segs),segs[-1:] )
        if tag!=last: print(f"{time.time()-T:6.1f} seq {q} n {len(segs)} target {re.findall(r'TARGETDURATION:(\d+)',s)} durs {durs[-6:]} disc {s.count('DISCONTINUITY')} list {d*1000:.0f}ms"); last=tag
        for x,du in list(zip(segs,durs))[-3:] if not seen else zip(segs,durs):
            if x in seen: continue
            try: _,b2,a2,d2,h2=get(urllib.parse.urljoin(uu,x)); seen[x]=1; print(f"{time.time()-T:6.1f}   seg {x[-46:]} {du}s {len(b2)/1e6:.2f}MB first {a2*1000:.0f}ms all {d2:.2f}s = {len(b2)*8/1e6/d2:.1f} Mbps, needs {len(b2)*8/1e6/du:.1f}"); open('/tmp/last.ts','ab').write(b2)
            except Exception as e: seen[x]=1; print(f'{time.time()-T:6.1f}   seg {x[-46:]} FAIL {e}')
        time.sleep(1)
    print(subprocess.run("ffprobe -v error -show_entries stream=codec_name,profile,width,height,r_frame_rate,avg_frame_rate,has_b_frames,field_order,level,sample_rate,channels:format=duration,bit_rate -of default=nw=1 /tmp/last.ts; ffmpeg -v warning -i /tmp/last.ts -f null - 2>&1 | sort | uniq -c | sort -rn | head -20; ffprobe -v error -select_streams v -show_entries packet=pts_time,flags -of csv=p=0 /tmp/last.ts | awk -F, '{if(p!=\"\"&&($1-p>0.5||$1-p<-0.5))print \"video jump\",p,$1;p=$1; if($2~/K/)k++}END{print \"key\",k,\"packets\",NR}' | tail -25; ffprobe -v error -select_streams a -show_entries packet=pts_time -of csv=p=0 /tmp/last.ts | awk -F, '{if(p!=\"\"&&($1-p>0.2||$1-p<-0.1))print \"audio jump\",p,$1;p=$1}' | tail -25",shell=True,capture_output=True,text=True).stdout)
    subprocess.run('rm -f /tmp/last.ts',shell=True)
for u in sys.argv[2:]:
    try: look(u,float(sys.argv[1]))
    except Exception as e: print('FAILED',u,e)
