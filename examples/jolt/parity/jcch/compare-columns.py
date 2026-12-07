#!/usr/bin/env python3
"""Compare all transactionally published column groups from two closed stores without copying their payloads. Do not write the input stores during comparison."""
import argparse
import ctypes as ct
import hashlib
import json
from contextlib import ExitStack
from pathlib import Path

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--library",type=Path,required=True)
parser.add_argument("--jvm-fed",type=Path,required=True,help="Native DB filled by the captured original JVM Datoms")
parser.add_argument("--native-raw",type=Path,required=True,help="Native DB filled from the original source tables")
parser.add_argument("--output",type=Path,required=True)
parser.add_argument("--groups",type=int,default=8)
parser.add_argument("--raw-revision",default="bb8e7cc580ae8b82313cf9a345ae232be3c94942")
parser.add_argument("--jvm-fed-revision",default="f10c61d568ca665ce84422c924455a95bc80f5bc")
a=parser.parse_args()
if a.groups < 1 or any(len(r) != 40 for r in [a.raw_revision, a.jvm_fed_revision]):
    parser.error("Supply the positive group count and full source revisions")
lib=ct.CDLL(str(a.library.resolve()))
ptr=ct.c_void_p
class Val(ct.Structure):
    _fields_=[("size",ct.c_size_t),("data",ptr)]
def function(name, restype, *types):
    fn=getattr(lib,name)
    fn.argtypes=types
    fn.restype=restype
    return fn
create=function("mdb_env_create",ct.c_int,ct.POINTER(ptr))
open_env=function("mdb_env_open",ct.c_int,ptr,ct.c_char_p,ct.c_uint,ct.c_uint)
close_env=function("mdb_env_close",None,ptr)
begin=function("mdb_txn_begin",ct.c_int,ptr,ptr,ct.c_uint,ct.POINTER(ptr))
abort=function("mdb_txn_abort",None,ptr)
dbopen=function("mdb_dbi_open",ct.c_int,ptr,ct.c_char_p,ct.c_uint,ct.POINTER(ct.c_uint))
cur_open=function("mdb_cursor_open",ct.c_int,ptr,ct.c_uint,ct.POINTER(ptr))
cur_close=function("mdb_cursor_close",None,ptr)
get=function("mdb_cursor_get",ct.c_int,ptr,ct.POINTER(Val),ct.POINTER(Val),ct.c_uint)
message=function("mdb_strerror",ct.c_char_p,ct.c_int)
def check(rc):
    if rc:
        raise RuntimeError(message(rc).decode())
def receipt(path):
    if not (path/"data.mdb").is_file():
        raise FileNotFoundError(path)
    artifacts={}
    with ExitStack() as stack:
        env,txn,cursor=ptr(),ptr(),ptr()
        db=ct.c_uint()
        check(create(ct.byref(env)))
        stack.callback(close_env,env)
        # These are explicitly closed, immutable benchmark inputs. DLMDB on macOS
        # needs NOLOCK for a read-only mapping of its existing shared lock file.
        check(open_env(env,bytes(path.resolve()),0x20000 | 0x400000,0o600))
        check(begin(env,None,0x20000,ct.byref(txn)))
        stack.callback(abort,txn)
        check(dbopen(txn,None,0,ct.byref(db)))
        check(cur_open(txn,db.value,ct.byref(cursor)))
        stack.callback(cur_close,cursor)
        k,v=Val(),Val()
        rc=get(cursor,ct.byref(k),ct.byref(v),0)
        while rc == 0:
            key=ct.string_at(k.data,k.size)
            if key.startswith(b"column/"):
                payload=memoryview((ct.c_ubyte*v.size).from_address(v.data)).cast("B") if v.size else b""
                artifacts[key.decode()]={"bytes":v.size,"sha256":hashlib.sha256(payload).hexdigest()}
            rc=get(cursor,ct.byref(k),ct.byref(v),8)
        if rc != -30798:
            check(rc)
    groups={key.split("/")[1] for key in artifacts}
    if groups!={str(i) for i in range(1,a.groups+1)}:
        raise ValueError(f"Unexpected group set: {groups}")
    return artifacts
actual,expected=receipt(a.native_raw),receipt(a.jvm_fed)
if actual!=expected:
    changed=sorted(k for k in actual.keys()|expected.keys() if actual.get(k)!=expected.get(k))
    raise SystemExit(f"Column payloads differ at {changed}")
report={"original_jvm":"fc56446e29e0384e4ce5e373c29b6c524c263255","jvm_fed_native":a.jvm_fed_revision,
        "raw_native":a.raw_revision,"groups":a.groups,
        "keys":len(actual),"bytes":sum(v["bytes"] for v in actual.values()),"columns":actual}
a.output.write_text(json.dumps(report,indent=2,sort_keys=True)+"\n")
print("RAW-COLUMN-PAYLOADS-EXACT",report["groups"],report["keys"],report["bytes"])
