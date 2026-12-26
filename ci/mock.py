# Stands in for the OpenSubtitles plugin: one result, and "downloading" it puts a file next to the film
import http.server,json,re,shutil,urllib.request,os
class H(http.server.BaseHTTPRequestHandler):
    def jf(s,path,m='GET'):
        r=urllib.request.Request('http://127.0.0.1:8096'+path,method=m,headers={'Authorization':s.headers['Authorization']},data=b'' if m=='POST' else None); return urllib.request.urlopen(r).read()
    def out(s,c,b=b''): s.send_response(c); s.send_header('Content-Type','application/json'); s.send_header('Content-Length',str(len(b))); s.end_headers(); s.wfile.write(b)
    def do_GET(s): s.out(200,json.dumps([{"Id":"m1","Name":"Mock.Film.French","ProviderName":"Mock","Format":"srt","DownloadCount":7}]).encode())
    def do_POST(s):
        i=re.search(r'/Items/([^/]+)/',s.path).group(1); u=json.loads(s.jf('/Users/Me'))['Id']; p=json.loads(s.jf(f'/Items/{i}?userId={u}'))['Path']
        shutil.copy('fr.srt','media/'+os.path.splitext(p.split('/media/')[1])[0]+'.fre.srt'); s.jf(f'/Items/{i}/Refresh?metadataRefreshMode=Default','POST'); s.out(204)
    def log_message(s,*a): pass
http.server.ThreadingHTTPServer(('127.0.0.1',8111),H).serve_forever()
