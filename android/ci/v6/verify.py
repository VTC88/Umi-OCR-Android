"""Synthetic-only replay gate. Input is frozen before running the OCR."""
import hashlib,json,pathlib,sys,unicodedata
P=pathlib.Path
corpus,tsv,refs=map(P,sys.argv[1:])
sha=lambda path:hashlib.sha256(path.read_bytes()).hexdigest()
assert sha(corpus/'gold.json')=='f1398b7ac7c1fe6f24f7d60d6090574293538d5be8bf2c9cd342e41e585596c2'
gold=json.loads((corpus/'gold.json').read_text())
pages={}
for line in tsv.read_text().splitlines():
    a,b,c,d,e,*rest=line.split('\t')
    if a=='@':
        assert b not in pages
        pages[b]=rows=[]
        size=(int(c),int(d)); strips=int(e)
        assert strips==(2 if b=='seam.png' else 1)
    else:
        l,t,r,btm=map(int,(a,b,c,d))
        assert 0<=l<r<=size[0] and 0<=t<btm<=size[1]
        rows.append((l,t,r,btm,e))
assert set(pages)==set(gold)
def norm(s):return ''.join(unicodedata.normalize('NFKC',s).split())
def edit(x,y):
    row=list(range(len(y)+1))
    for i,a in enumerate(x):
        cur=[i+1]
        for j,b in enumerate(y):cur.append(min(cur[-1]+1,row[j+1]+1,row[j]+(a!=b)))
        row=cur
    return row[-1]
def assess(truth,got,fields):
    x,y=map(''.join,(truth,got))
    # A field must exist in the correct row, not just somewhere on the page.
    hits=0
    for field in fields:
        expected=[i for i,text in enumerate(truth) if field in norm(text)]
        assert len(expected)==1,field
        i=expected[0]
        hits+=int(i<len(got) and field in norm(got[i]))
    return dict(lines=len(got),norm_chars=len(norm(x)),norm_edits=edit(norm(x),norm(y)),
                strict_chars=len(x),strict_edits=edit(x,y),correct_fields=hits,fields=len(fields))
summaries={'app':{},'reference':{}}
for name,meta in gold.items():
    assert sha(corpus/name)==meta['sha256']
    actual=pages[name];truth=meta['lines']
    assert len(actual)==len(truth),(name,actual)
    for (l,t,r,b,_),box in zip(actual,meta['boxes']):
        x=(box[0]+box[2])/2;y=(box[1]+box[3])/2
        assert l<=x<r and t<=y<b,(name,box,l,t,r,b)
    ref=json.loads((refs/(P(name).stem+'-ref.json')).read_text())
    assert ref['det']=='tiny' and ref['rec']=='v6_small'
    summaries['reference'][name]=assess(truth,ref['lines'],meta['fields'])
    summaries['app'][name]=assess(truth,[v[-1] for v in actual],meta['fields'])
for label,pages in summaries.items():
    pages['total']={k:sum(p[k] for p in pages.values()) for k in next(iter(pages.values()))}
print(json.dumps(summaries,ensure_ascii=False,indent=2))
for name,app in summaries['app'].items():
    assert app['correct_fields']==app['fields'],(name,app)
    assert app['norm_edits']<=summaries['reference'][name]['norm_edits'],(name,app)
