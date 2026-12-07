"""Damage the last selected row page in a copied, immutable-v2 station index."""
import argparse
import struct
from pathlib import Path

parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('index',type=Path)
parser.add_argument('--attribute',default=':reading/station')
parser.add_argument('--key',type=int,default=11)
args=parser.parse_args()
path,=args.index.glob(args.attribute.encode().hex()+'-*.rdi2')
with path.open('r+b') as f:
    raw=f.read(112)
    assert raw[:8]==b'DLVRDI2\x00'
    width, = struct.unpack_from('<Q',raw,64)
    payload, rows, _ = struct.unpack_from('<QQQ',raw,88)
    band=args.key%4096
    for t in reversed(range((width+65535)//65536)):
        f.seek(payload+4*(t*4097+band))
        lo,hi=struct.unpack('<II',f.read(8))
        if lo!=hi:
            assert t
            at=rows+2*(hi-1)
            f.seek(at)
            word,=struct.unpack('<H',f.read(2))
            f.seek(at)
            f.write(struct.pack('<H',word^1))
            print(path.name,t,at)
            break
    else:
        raise AssertionError('Expected indexed posting in late tiles')
