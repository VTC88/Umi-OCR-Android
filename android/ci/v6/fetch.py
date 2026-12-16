"""Explicit build-time download only. No support code or input images transmitted."""
from hashlib import sha256
from pathlib import Path
from urllib.request import urlopen
import sys

root=Path(sys.argv[1])
root.mkdir(parents=True,exist_ok=True)
base='https://www.modelscope.cn/models/RapidAI/RapidOCR/resolve/v3.10.0/onnx/PP-OCRv6/'
for remote,n,digest in [
    ('det/PP-OCRv6_det_tiny.onnx',1829618,'f42c0fbd294d95eac1a550e131b277dac97462c8025fa4b6c3cec1b7894bd3d5'),
    ('rec/PP-OCRv6_rec_small.onnx',21234383,'6f327246b50388f3c176ae304bd95767ea6dc0c9ae92153ef8cbe210b3c14884')
]:
    local=root/Path(remote).name
    if local.exists():
        data=local.read_bytes()
    else:
        with urlopen(base+remote,timeout=180) as stream:
            data=stream.read(n+1)
    if len(data)!=n or sha256(data).hexdigest()!=digest:
        raise SystemExit('Invalid model: '+remote)
    if not local.exists():
        with local.open('xb') as file:file.write(data)
    print(local.name,len(data),digest)
