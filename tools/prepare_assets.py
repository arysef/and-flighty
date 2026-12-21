"""Generate the packaged offline airport list + generalized Natural Earth geometry."""
from pathlib import Path
import os, sys, json, math, struct, importlib.metadata
import airportsdata

OUT = Path(__file__).resolve().parents[1]/"app/src/main/assets"
SOURCE = Path(sys.argv[1])
OUT.mkdir(parents=True, exist_ok=True)
airports = airportsdata.load("IATA")
with (OUT/"airports.tsv").open("w",encoding="utf8") as out:
    for code,p in sorted(airports.items()):
        if len(code)!=3 or not code.isalpha() or not p['tz']:continue
        fields=(code,p['city'] or p['name'],p['name'],p['country'],p['lat'],p['lon'],p['tz'],p['icao'])
        print(*(str(i).replace("\t"," ").replace("\n"," ") for i in fields),sep="\t",file=out)
lic = next(p for p in importlib.metadata.files("airportsdata") if str(p).endswith("/LICENSE"))
(OUT/"airportsdata.LICENSE").write_bytes(lic.locate().read_bytes())

def simplify(points, threshold):
    keep={0,len(points)-1}
    stack=[(0,len(points)-1)]
    while stack:
        start, end=stack.pop()
        x,y=points[start]
        dx,dy=points[end][0]-x,points[end][1]-y
        denom=dx*dx+dy*dy or 1
        far=threshold*threshold
        index=None
        for i in range(start+1,end):
            px=points[i][0]-x
            py=points[i][1]-y
            w=min(1,max(0,(px*dx+py*dy)/denom))
            d=(px-dx*w)**2+(py-dy*w)**2
            if d>far:
                far,index=d,i
        if index is not None:
            keep.add(index)
            stack.extend([(start,index),(index,end)])
    return [points[i] for i in sorted(keep)]

paths=[]
for layer,filename in enumerate(("land","lakes","borders","states")):
    data=json.loads((SOURCE/(filename+".geojson")).read_text())
    for f in data['features']:
        g=f['geometry']
        c=g['coordinates']
        if g['type']=='Polygon': parts=[c[0]]
        elif g['type']=='MultiPolygon':parts=[a[0] for a in c]
        elif g['type']=='LineString':parts=[c]
        elif g['type']=='MultiLineString':parts=c
        else:raise RuntimeError(g['type'])
        for part in parts:
            if len(part)<2:continue
            xy=simplify(part,0.072 if layer<2 else 0.055)
            if len(xy)<(4 if layer<2 else 2):continue
            paths.append((layer,xy))
with (OUT/"earth.bin").open("wb") as out:
    out.write(struct.pack('>i',len(paths)))
    for layer,points in paths:
        out.write(struct.pack('>Bi',layer,len(points)))
        for lon,lat in points:
            out.write(struct.pack('>hh',round(lon*160),round(lat*320)))
print(len(paths),"map paths,",sum(len(p)for _,p in paths),"coordinates")
