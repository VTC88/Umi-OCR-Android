"""Verify weight identity and alphabet, then extract only the three known V6 assets."""
from hashlib import sha256
from pathlib import Path
import sys,zipfile

expected={
'PP-OCRv6_det_tiny.onnx':'f42c0fbd294d95eac1a550e131b277dac97462c8025fa4b6c3cec1b7894bd3d5',
'PP-OCRv6_rec_small.onnx':'6f327246b50388f3c176ae304bd95767ea6dc0c9ae92153ef8cbe210b3c14884',
'labels-v6.utf8':'f7aa897ca828a4c7c9e2739c30f9161a33306d532f020bcdb91dcfb664a5507e',
'rec-v4.onnx':'48fc40f24f6d2a207a2b1091d3437eb3cc3eb6b676dc3ef9c37384005483683b',
'labels.utf8':'28b2362ad4ab2dc38769aa72feb535e3a9ddb3fd2a7585a05920e6393b1dc7f7'}
notices={'Apache-2.0.license','ORT-LICENSE.license','ORT-ThirdPartyNotices.license','NOTICE.md','V6-NOTICE.md'}
apk=Path(sys.argv[1]); dest=Path(sys.argv[2]); dest.mkdir(parents=True,exist_ok=True)
print(apk.name,sha256(apk.read_bytes()).hexdigest())
with zipfile.ZipFile(apk) as z:
    names=[n[11:] for n in z.namelist() if n.startswith('assets/ocr/')]
    assert sorted(names)==sorted(set(expected)|notices)
    assert not any('v6-smoke' in n for n in z.namelist())
    for name in names:
        info=z.getinfo('assets/ocr/'+name)
        assert 0<info.file_size<=22000000
        data=z.read(info)
        if name in expected:
            assert sha256(data).hexdigest()==expected[name]
        if name.endswith('.onnx'):
            assert info.compress_type==zipfile.ZIP_STORED
        if name.startswith('PP-OCRv6') or name=='labels-v6.utf8':
            (dest/name).write_bytes(data)
        print(name,len(data),sha256(data).hexdigest())
labels=(dest/'labels-v6.utf8').read_bytes()
assert len(labels.decode().split('\n'))==18708
assert (dest/'PP-OCRv6_rec_small.onnx').read_bytes().endswith(labels)
