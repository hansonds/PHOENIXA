
def t(s,sep=','): return f"{s//3600:02d}:{s%3600//60:02d}:{s%60:02d}{sep}000"
for f,x in (('en','English line'),('de','<i>Deutsche</i> Zeile'),('ml','മലയാളം വരി'),('fr','Ligne francaise')):
    open(f+'.srt','w').write(''.join(f"{n+1}\n{t(n*4)} --> {t(n*4+4)}\n{x} {n}"+("\nzweite Zeile" if f=='de' and n%2 else '')+"\n\n" for n in range(300)))
def a(s): return f"{s//3600}:{s%3600//60:02d}:{s%60:02d}.00"
open('ta.ass','w').write("""[Script Info]
ScriptType: v4.00+
PlayResX: 1280
PlayResY: 536

[V4+ Styles]
Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
Style: Default,Arial,40,&H00FFFFFF,&H000000FF,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,2,2,2,10,10,10,1

[Events]
Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
"""+''.join(f"Dialogue: 0,{a(n*4)},{a(n*4+4)},Default,,0,0,0,,Tamil line {n}\n" for n in range(300)))
# Picture subtitles (PGS): a white bar at the bottom for 3 of every 4 seconds
import struct
def seg(t,kind,d): return b'PG'+struct.pack('>IIBH',int(t*90000),0,kind,len(d))+d
def pgs(name,w):
    o=b''; H=40; X=(1280-w)//2; Y=470; line=bytes([0,0xC0|w>>8,w&255,1,0,0]); rle=line*H
    for n in range(300):
        for t,on in ((n*4,1),(n*4+3,0)):
            pcs=struct.pack('>HHBHBBBB',1280,536,0x10,n*2+1-on,0x80 if on else 0,0,0,on)+(struct.pack('>HBBHH',0,0,0,X,Y) if on else b'')
            o+=seg(t,0x16,pcs)+seg(t,0x17,struct.pack('>BBHHHH',1,0,X,Y,w,H))
            if on: o+=seg(t,0x14,bytes([0,0,1,235,128,128,255]))+seg(t,0x15,struct.pack('>HBB',0,0,0xC0)+(len(rle)+4).to_bytes(3,'big')+struct.pack('>HH',w,H)+rle)
            o+=seg(t,0x80,b'')
    open(name,'wb').write(o)
pgs('p1.sup',400); pgs('p2.sup',800)
