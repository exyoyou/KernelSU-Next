#!/usr/bin/env python3
"""打印 KernelSU 内核在 APK 签名块里看到的内容。

逻辑与 kernel/manager/apk_sign.c 一致：列出 APK Signing Block 里的每个块 id，
对 v2 块打印第一个证书的大小和 SHA-256。
把 SIZE/HASH 和 KSU_NEXT_MANAGER_SIZE/KSU_NEXT_MANAGER_HASH 对比即可。

用法：python3 scripts/youyou_apk_cert.py <app.apk>
"""
import hashlib
import struct
import sys

V2 = 0x7109871A
VERITY_PADDING = 0x42726577
CERT_MAX_LENGTH = 1024


def main(path):
    data = open(path, "rb").read()
    eocd = data.rfind(b"PK\x05\x06")
    if eocd < 0:
        sys.exit("不是 zip 文件")
    cd_off = struct.unpack("<I", data[eocd + 16:eocd + 20])[0]
    if data[cd_off - 16:cd_off] != b"APK Sig Block 42":
        sys.exit("没有 APK Signing Block（只有 v1 签名或未签名的 APK）")
    size = struct.unpack("<Q", data[cd_off - 24:cd_off - 16])[0]
    pos, end = cd_off - size, cd_off - 24

    ok = True
    v2_count = 0
    while pos < end:
        pair_len, = struct.unpack("<Q", data[pos:pos + 8])
        block_id, = struct.unpack("<I", data[pos + 8:pos + 12])
        value = data[pos + 12:pos + 8 + pair_len]
        if block_id == V2:
            v2_count += 1
            q = 4 + 4 + 4  # signers 序列、signer、signed data 的长度字段
            digests_len, = struct.unpack("<I", value[q:q + 4])
            q += 4 + digests_len + 4  # 跳过 digests 和 certificates 序列长度字段
            cert_len, = struct.unpack("<I", value[q:q + 4])
            cert = value[q + 4:q + 4 + cert_len]
            print("块 0x%08x  v2 签名" % block_id)
            print("SIZE=0x%x（%d 字节）" % (cert_len, cert_len))
            print("HASH=%s" % hashlib.sha256(cert).hexdigest())
            if cert_len > CERT_MAX_LENGTH:
                print("!! 证书超过 %d 字节：内核会拒绝（cert length overlimit）" % CERT_MAX_LENGTH)
                ok = False
        elif block_id == VERITY_PADDING:
            print("块 0x%08x  verity 填充（正常）" % block_id)
        else:
            print("!! 块 0x%08x  内核不允许（v3 或其他签名？）" % block_id)
            ok = False
        pos += 8 + pair_len

    if v2_count != 1:
        print("!! 应该正好有 1 个 v2 块，实际找到 %d 个" % v2_count)
        ok = False
    print("内核校验：%s" % ("通过" if ok else "会失败"))


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(sys.argv[1])
