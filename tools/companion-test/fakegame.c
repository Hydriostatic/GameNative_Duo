// Stand-in for a Windows game running under Wine, for testing the companion reader on Linux.
// It builds a fake PE image of "mono.dll" in anonymous, 64 KiB-aligned memory (like Wine does for
// images it cannot map straight from disk) and keeps the player's stats on the heap behind a
// pointer chain:  [mono.dll+0x1000] -> Player ; [Player+0x18] -> Stats ; Stats+0x10 = hp, +0x14 = max.
// A signature "48 8B 05 rel32" at mono.dll+0x2000 points at that slot RIP-relatively.
// Commands on stdin: "d N" damage, "h N" heal, "m N" set max, "r" move Stats to a new heap block.
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>

typedef struct { char pad[0x10]; int32_t hp; int32_t max; } Stats;
typedef struct { char pad[0x18]; Stats *stats; } Player;

static void put16(uint8_t *p, uint16_t v) { memcpy(p, &v, 2); }
static void put32(uint8_t *p, uint32_t v) { memcpy(p, &v, 4); }

static uint8_t *make_pe(const char *export_name, int is_dll) {
    size_t size = 0x10000;
    uint8_t *raw = mmap(NULL, size * 2, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    uint8_t *img = (uint8_t *)(((uintptr_t)raw + 0xFFFF) & ~(uintptr_t)0xFFFF);
    // unmap the slack so the image starts its own region in /proc/PID/maps
    if (img > raw) munmap(raw, img - raw);
    munmap(img + size, (raw + size * 2) - (img + size));
    memset(img, 0, size);
    img[0] = 'M'; img[1] = 'Z';
    put32(img + 0x3C, 0x80);
    uint8_t *pe = img + 0x80;
    memcpy(pe, "PE\0\0", 4);
    uint8_t *coff = pe + 4;
    put16(coff, 0x8664);
    put32(coff + 4, 0x5F00BA11);                // TimeDateStamp (build fingerprint)
    put16(coff + 18, is_dll ? 0x2022 : 0x0022);
    uint8_t *opt = coff + 20;
    put16(opt, 0x20b);
    put32(opt + 56, (uint32_t)size);            // SizeOfImage
    put32(opt + 112, 0x3000);                   // export directory RVA
    put32(img + 0x3000 + 12, 0x3100);           // export Name RVA
    strcpy((char *)img + 0x3100, export_name);
    (void)is_dll;
    return img;
}

int main(void) {
    setvbuf(stdout, NULL, _IONBF, 0);
    uint8_t *mono = make_pe("mono.dll", 1);
    Player **slot = (Player **)(mono + 0x1000);

    // signature: 48 8B 05 <rel32 to slot>
    uint8_t *code = mono + 0x2000;
    code[0] = 0x48; code[1] = 0x8B; code[2] = 0x05;
    int32_t rel = (int32_t)((uint8_t *)slot - (code + 3 + 4));
    memcpy(code + 3, &rel, 4);
    code[7] = 0x48; code[8] = 0x85; code[9] = 0xC0;

    // churn the heap a little so addresses differ between runs
    void *junk = malloc(1 + (rand() ^ (uintptr_t)&junk) % 4096);
    (void)junk;

    Player *player = calloc(1, sizeof(Player));
    player->stats = calloc(1, sizeof(Stats));
    player->stats->hp = 120;
    player->stats->max = 150;
    *slot = player;
    printf("ready hp=%d max=%d\n", player->stats->hp, player->stats->max);

    char line[64];
    while (fgets(line, sizeof line, stdin)) {
        int n = 0;
        Stats *s = player->stats;
        if (line[0] == 'q') break;
        if (sscanf(line + 1, "%d", &n) < 1) n = 0;
        switch (line[0]) {
            case 'd': s->hp -= n; if (s->hp < 0) s->hp = 0; break;
            case 'h': s->hp += n; if (s->hp > s->max) s->hp = s->max; break;
            case 'm': s->max = n; break;
            case 'r': {
                Stats *moved = calloc(1, sizeof(Stats) + 64);
                *moved = *s;
                player->stats = moved;
                memset(s, 0xCC, sizeof(Stats)); // old block now garbage
                break;
            }
        }
        printf("ok hp=%d max=%d\n", player->stats->hp, player->stats->max);
    }
    return 0;
}
