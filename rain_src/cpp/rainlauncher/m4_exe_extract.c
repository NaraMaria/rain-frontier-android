/*
 * m4_exe_extract.c - Selective extractor for embedded 7z archives (NSIS installers).
 * Uses LZMA SDK 24.08 (Public Domain) with no external dependencies.
 *
 * Extracts only the required launcher files:
 *   - pi.pak, ei.pak, ps.pak        -> <out_dir>/<nama>.pak
 *   - resources/app.asar            -> <out_dir>/resources/app.asar
 */
#define _FILE_OFFSET_BITS 64
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>
#include <sys/stat.h>
#include <errno.h>

#include "lzma/7z.h"
#include "lzma/7zBuf.h"
#include "lzma/7zCrc.h"

/* Minimal allocator implementation (avoids needing separate 7zAlloc.c). */
static void *sz_alloc_fn(ISzAllocPtr p, size_t size)
{
    (void)p;
    return size ? malloc(size) : NULL;
}
static void sz_free_fn(ISzAllocPtr p, void *address)
{
    (void)p;
    free(address);
}

typedef struct {
    ISeekInStream vt;
    FILE *fp;
    int64_t base_off;
    int64_t arc_len;
} offset_stream_t;

static SRes offset_read(ISeekInStreamPtr pp, void *buf, size_t *size)
{
    offset_stream_t *s = Z7_CONTAINER_FROM_VTBL(pp, offset_stream_t, vt);
    size_t want = *size;
    if (want == 0) return SZ_OK;
    int64_t pos = ftello(s->fp) - s->base_off;
    if (pos < 0 || pos >= s->arc_len) {
        *size = 0;
        return SZ_OK;
    }
    int64_t rem = s->arc_len - pos;
    if ((int64_t)want > rem) want = (size_t)rem;
    size_t got = fread(buf, 1, want, s->fp);
    *size = got;
    if (got == 0 && ferror(s->fp)) return SZ_ERROR_READ;
    return SZ_OK;
}

static SRes offset_seek(ISeekInStreamPtr pp, Int64 *pos, ESzSeek origin)
{
    offset_stream_t *s = Z7_CONTAINER_FROM_VTBL(pp, offset_stream_t, vt);
    int64_t target = 0;
    if (origin == SZ_SEEK_SET) {
        target = *pos;
    } else if (origin == SZ_SEEK_CUR) {
        int64_t cur = ftello(s->fp) - s->base_off;
        target = cur + *pos;
    } else if (origin == SZ_SEEK_END) {
        target = s->arc_len + *pos;
    } else {
        return SZ_ERROR_PARAM;
    }
    if (target < 0) target = 0;
    if (target > s->arc_len) target = s->arc_len;
    if (fseeko(s->fp, s->base_off + target, SEEK_SET) != 0) return SZ_ERROR_READ;
    *pos = target;
    return SZ_OK;
}

static uint32_t le32(const uint8_t *p)
{
    return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}

static uint64_t le64(const uint8_t *p)
{
    return (uint64_t)le32(p) | ((uint64_t)le32(p + 4) << 32);
}

/* Scans the file for a valid 7z archive header (magic bytes + 32-byte CRC). */
static int find_embedded_7z(FILE *fp, int64_t file_len, int64_t *out_off, int64_t *out_len)
{
    static const uint8_t magic[6] = { 0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C };
    const size_t chunk = 65536u;
    uint8_t *buf = (uint8_t *)malloc(chunk + 32u);
    if (!buf) return -1;

    int64_t pos = 0;
    size_t carry = 0;
    while (pos < file_len) {
        if (fseeko(fp, pos, SEEK_SET) != 0) break;
        size_t n = fread(buf + carry, 1, chunk, fp);
        if (n == 0) break;
        size_t total = carry + n;
        for (size_t i = 0; i + 32u <= total; i++) {
            if (buf[i] == magic[0] && memcmp(buf + i, magic, 6) == 0) {
                /* Verifikasi CRC32 StartHeader (bytes 12..31) terhadap bytes 8..11 */
                uint32_t expect_crc = le32(buf + i + 8);
                uint32_t calc_crc = CrcCalc(buf + i + 12, 20);
                if (expect_crc == calc_crc) {
                    uint64_t next_off = le64(buf + i + 12);
                    uint64_t next_sz  = le64(buf + i + 20);
                    int64_t cand_off = pos - (int64_t)carry + (int64_t)i;
                    if (cand_off >= 0 && file_len > 32 &&
                        next_off <= (uint64_t)file_len - 32ULL &&
                        next_sz > 0ULL &&
                        next_sz <= (uint64_t)file_len - 32ULL - next_off) {
                        uint64_t arc_sz = 32ULL + next_off + next_sz;
                        if ((uint64_t)cand_off <= (uint64_t)file_len - arc_sz) {
                            *out_off = cand_off;
                            *out_len = (int64_t)arc_sz;
                            free(buf);
                            return 0;
                        }
                    }
                }
            }
        }
        if (total >= 31u) {
            memmove(buf, buf + total - 31u, 31u);
            carry = 31u;
        } else {
            carry = total;
        }
        pos += (int64_t)n;
    }
    free(buf);
    return -1;
}

static void mkdirs_p(const char *path)
{
    char tmp[1024];
    snprintf(tmp, sizeof(tmp), "%s", path);
    size_t len = strlen(tmp);
    if (len == 0) return;
    if (tmp[len - 1] == '/') tmp[len - 1] = '\0';
    for (char *p = tmp + 1; *p; p++) {
        if (*p == '/') {
            *p = '\0';
            mkdir(tmp, 0755);
            *p = '/';
        }
    }
    mkdir(tmp, 0755);
}

static void utf16_to_ascii(const UInt16 *src, size_t len, char *dst, size_t dst_cap)
{
    size_t o = 0;
    for (size_t i = 0; i < len && src[i] != 0 && o + 1 < dst_cap; i++) {
        UInt16 ch = src[i];
        if (ch == '\\') ch = '/';
        dst[o++] = (ch < 128u) ? (char)ch : '_';
    }
    dst[o] = '\0';
}

/* Checks whether a 7z entry matches a required file; writes rel_out if matched. */
static int match_needed_entry(const char *name, char *rel_out, size_t rel_cap)
{
    const char *base = strrchr(name, '/');
    base = base ? base + 1 : name;

    /* pi.pak, ei.pak, ps.pak di root atau subfolder mana pun */
    if (strcasecmp(base, "pi.pak") == 0 ||
        strcasecmp(base, "ei.pak") == 0 ||
        strcasecmp(base, "ps.pak") == 0) {
        snprintf(rel_out, rel_cap, "%.64s", base);
        return 1;
    }
    /* resources/app.asar */
    if (strcasecmp(base, "app.asar") == 0) {
        snprintf(rel_out, rel_cap, "resources/app.asar");
        return 2;
    }
    return 0;
}

int m4_extract_launcher_exe(const char *exe_path, const char *launcher_dir,
                            int *out_pak_cnt, int *out_has_asar,
                            char *err_buf, size_t err_cap)
{
    if (out_pak_cnt) *out_pak_cnt = 0;
    if (out_has_asar) *out_has_asar = 0;
    if (err_buf && err_cap) err_buf[0] = '\0';

    static int crc_init = 0;
    if (!crc_init) { CrcGenerateTable(); crc_init = 1; }

    FILE *fp = fopen(exe_path, "rb");
    if (!fp) {
        if (err_buf && err_cap) snprintf(err_buf, err_cap, "Failed to open file: %s", strerror(errno));
        return -1;
    }
    if (fseeko(fp, 0, SEEK_END) != 0) {
        fclose(fp);
        if (err_buf && err_cap) snprintf(err_buf, err_cap, "Failed to read file size");
        return -2;
    }
    int64_t file_len = ftello(fp);
    if (file_len <= 0) {
        fclose(fp);
        if (err_buf && err_cap) snprintf(err_buf, err_cap, "Failed to read file size");
        return -2;
    }
    int64_t arc_off = 0, arc_len = 0;
    if (find_embedded_7z(fp, file_len, &arc_off, &arc_len) != 0) {
        fclose(fp);
        if (err_buf && err_cap)
            snprintf(err_buf, err_cap, "7z archive not found inside this .exe installer");
        return -3;
    }

    offset_stream_t st;
    memset(&st, 0, sizeof(st));
    st.vt.Read = offset_read;
    st.vt.Seek = offset_seek;
    st.fp = fp;
    st.base_off = arc_off;
    st.arc_len = arc_len;
    fseeko(fp, arc_off, SEEK_SET);

    CLookToRead2 look;
    LookToRead2_CreateVTable(&look, False);
    look.realStream = &st.vt;
    const size_t look_buf_sz = 1u << 16;
    look.buf = (Byte *)malloc(look_buf_sz);
    if (!look.buf) {
        fclose(fp);
        if (err_buf && err_cap) snprintf(err_buf, err_cap, "Out of memory (look buffer)");
        return -4;
    }
    look.bufSize = look_buf_sz;
    LookToRead2_INIT(&look);

    ISzAlloc alloc_imp  = { sz_alloc_fn, sz_free_fn };
    ISzAlloc alloc_temp = { sz_alloc_fn, sz_free_fn };

    CSzArEx db;
    SzArEx_Init(&db);
    SRes res = SzArEx_Open(&db, &look.vt, &alloc_imp, &alloc_temp);
    if (res != SZ_OK) {
        free(look.buf);
        fclose(fp);
        if (err_buf && err_cap) snprintf(err_buf, err_cap, "SzArEx_Open failed (code=%d)", (int)res);
        return -5;
    }

    mkdirs_p(launcher_dir);
    UInt32 block_index = 0xFFFFFFFFu;
    Byte *out_buf = NULL;
    size_t out_buf_sz = 0;
    UInt16 *name_u16 = NULL;
    size_t name_cap = 0;
    int pak_cnt = 0, has_asar = 0;

    for (UInt32 i = 0; i < db.NumFiles; i++) {
        if (SzArEx_IsDir(&db, i)) continue;
        size_t nlen = SzArEx_GetFileNameUtf16(&db, i, NULL);
        if (nlen > name_cap) {
            UInt16 *nn = (UInt16 *)realloc(name_u16, nlen * sizeof(UInt16));
            if (!nn) { res = SZ_ERROR_MEM; break; }
            name_u16 = nn;
            name_cap = nlen;
        }
        SzArEx_GetFileNameUtf16(&db, i, name_u16);
        char name_ascii[512], rel_out[256];
        utf16_to_ascii(name_u16, nlen, name_ascii, sizeof(name_ascii));
        int kind = match_needed_entry(name_ascii, rel_out, sizeof(rel_out));
        if (!kind) continue;

        size_t offset = 0, out_sz = 0;
        res = SzArEx_Extract(&db, &look.vt, i, &block_index,
                             &out_buf, &out_buf_sz, &offset, &out_sz,
                             &alloc_imp, &alloc_temp);
        if (res != SZ_OK) {
            if (err_buf && err_cap)
                snprintf(err_buf, err_cap, "Failed to extract %s (code=%d)", rel_out, (int)res);
            break;
        }

        char full_out[1024], tmp_out[1032];
        snprintf(full_out, sizeof(full_out), "%s/%s", launcher_dir, rel_out);
        snprintf(tmp_out, sizeof(tmp_out), "%s.tmp", full_out);
        char *slash = strrchr(full_out, '/');
        if (slash) {
            *slash = '\0';
            mkdirs_p(full_out);
            *slash = '/';
        }
        FILE *ofp = fopen(tmp_out, "wb");
        if (!ofp) {
            res = SZ_ERROR_WRITE;
            if (err_buf && err_cap)
                snprintf(err_buf, err_cap, "Failed to write %s: %s", full_out, strerror(errno));
            break;
        }
        if (out_sz > 0 && fwrite(out_buf + offset, 1, out_sz, ofp) != out_sz) {
            fclose(ofp);
            remove(tmp_out);
            res = SZ_ERROR_WRITE;
            if (err_buf && err_cap) snprintf(err_buf, err_cap, "Truncated write: %s", full_out);
            break;
        }
        if (fclose(ofp) != 0 || rename(tmp_out, full_out) != 0) {
            remove(tmp_out);
            res = SZ_ERROR_WRITE;
            if (err_buf && err_cap) snprintf(err_buf, err_cap, "Failed to commit %s: %s", full_out, strerror(errno));
            break;
        }
        if (kind == 1) pak_cnt++;
        else if (kind == 2) has_asar = 1;
    }

    if (out_buf) alloc_imp.Free(&alloc_imp, out_buf);
    free(name_u16);
    SzArEx_Free(&db, &alloc_imp);
    free(look.buf);
    fclose(fp);

    if (res != SZ_OK) return -6;
    if (out_pak_cnt) *out_pak_cnt = pak_cnt;
    if (out_has_asar) *out_has_asar = has_asar;
    if (pak_cnt < 3 || !has_asar) {
        if (err_buf && err_cap)
            snprintf(err_buf, err_cap, "Incomplete launcher archive (pak=%d, asar=%d)", pak_cnt, has_asar);
        return -7;
    }
    return 0;
}

#ifdef M4_EXE_EXTRACT_CLI
int main(int argc, char **argv)
{
    if (argc < 3) {
        fprintf(stderr, "Usage: %s <setup.exe> <out_dir>\n", argv[0]);
        return 1;
    }
    int paks = 0, asar = 0;
    char err[256];
    int rc = m4_extract_launcher_exe(argv[1], argv[2], &paks, &asar, err, sizeof(err));
    if (rc != 0) {
        fprintf(stderr, "FAIL rc=%d: %s\n", rc, err);
        return 2;
    }
    printf("OK: pak=%d asar=%d\n", paks, asar);
    return 0;
}
#endif
