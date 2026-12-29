
# A far-away file server: 1.2 s before the first byte, 1 MB/s; logs every request
import http.server,os,re,sys,time
class H(http.server.BaseHTTPRequestHandler):
    protocol_version='HTTP/1.1'
    def do_HEAD(s): s.go(False)
    def do_GET(s): s.go(True)
    def go(s,body):
        f=os.path.join(sys.argv[1],os.path.basename(s.path.split('?')[0]))
        if not os.path.exists(f): s.send_error(404); return
        n=os.path.getsize(f); m=re.match(r'bytes=(\d+)-(\d*)',s.headers.get('Range') or ''); a=int(m.group(1)) if m else 0; b=int(m.group(2)) if m and m.group(2) else n-1
        print(f"{time.time():.2f} {s.command} {os.path.basename(f)} from {a/1e6:.2f} MB {(s.headers.get('User-Agent') or '')[:12]}",flush=True); time.sleep(1.2)
        s.send_response(206 if m else 200); s.send_header('Accept-Ranges','bytes'); s.send_header('Content-Length',str(b-a+1)); s.send_header('Content-Type','video/x-matroska')
        if m: s.send_header('Content-Range',f'bytes {a}-{b}/{n}')
        s.end_headers()
        if not body: return
        with open(f,'rb') as h:
            h.seek(a); left=b-a+1
            while left>0:
                d=h.read(min(65536,left))
                try: s.wfile.write(d)
                except Exception: return
                left-=len(d); time.sleep(0.02)
    def log_message(s,*a): pass
http.server.ThreadingHTTPServer(('0.0.0.0',8110),H).serve_forever()
