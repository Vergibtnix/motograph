// Erzeugt die App-Icons fuer die PWA (ohne Abhaengigkeiten, nur Node).
// Aufruf:  node scripts/generate-icons.mjs
// Motiv: der rot-orange Punkt aus der Topbar mit einer kurvigen Strasse.

import { deflateSync } from "node:zlib";
import { mkdirSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const OUT = join(dirname(fileURLToPath(import.meta.url)), "..", "src", "main", "resources", "static", "app", "icons");
const BG = [11, 17, 32];          // #0b1120 (Kartenseite)
const RED = [239, 68, 68];        // #ef4444
const ORANGE = [249, 115, 22];    // #f97316
const ROAD = [255, 255, 255];
const LINE = [11, 17, 32];

/**
 * maskable = Hintergrund bis zum Rand (Android schneidet selbst rund/eckig zu),
 * sonst abgerundetes Quadrat mit transparenten Ecken.
 * scale = Groesse des Motivs (maskable braucht Rand, siehe "safe zone" 80 %).
 */
function render(size, { maskable = false, scale = 1 } = {}) {
    const S = 4; // 4x4 Unterabtastung gegen Treppchen
    const px = new Uint8Array(size * size * 4);
    const c = size / 2;
    const radius = 0.40 * size * scale;
    const corner = 0.22 * size;

    // Strasse: S-Kurve von unten nach oben, x = f(y)
    const top = c - radius * 0.78;
    const bottom = c + radius * 0.78;
    const amp = radius * 0.34;
    const f = (y) => c + amp * Math.sin(((y - top) / (bottom - top)) * 2 * Math.PI);
    const df = (y) => amp * Math.cos(((y - top) / (bottom - top)) * 2 * Math.PI) * 2 * Math.PI / (bottom - top);
    const roadHalf = radius * 0.17;
    const lineHalf = radius * 0.025;

    for (let y = 0; y < size; y++) {
        for (let x = 0; x < size; x++) {
            let r = 0, g = 0, b = 0, a = 0;
            for (let sy = 0; sy < S; sy++) {
                for (let sx = 0; sx < S; sx++) {
                    const X = x + (sx + 0.5) / S;
                    const Y = y + (sy + 0.5) / S;
                    let color = null;

                    // Hintergrund (bei "any" mit runden Ecken)
                    const insideBg = maskable || roundedSquare(X, Y, size, corner);
                    if (insideBg) color = BG;

                    // Kreis mit Verlauf
                    const d = Math.hypot(X - c, Y - c);
                    if (d <= radius) {
                        const t = Math.min(1, Math.max(0, ((X - c) + (Y - c)) / (2 * radius) + 0.5));
                        color = mix(RED, ORANGE, t);

                        // Strasse (Abstand zur Kurve, senkrecht genaehert)
                        if (Y >= top - roadHalf && Y <= bottom + roadHalf) {
                            const yy = Math.min(bottom, Math.max(top, Y));
                            const dist = Math.abs(X - f(yy)) / Math.sqrt(1 + df(yy) ** 2) + Math.abs(Y - yy);
                            if (dist <= roadHalf) {
                                color = ROAD;
                                // gestrichelte Mittellinie
                                const dash = Math.floor(((yy - top) / (bottom - top)) * 9) % 2 === 0;
                                if (dash && dist <= lineHalf * 1.6) color = LINE;
                            }
                        }
                    }

                    if (color) {
                        r += color[0]; g += color[1]; b += color[2]; a += 255;
                    }
                }
            }
            const n = S * S;
            const i = (y * size + x) * 4;
            // Farben vormultipliziert gesammelt -> durch Deckkraft teilen
            const alpha = a / n;
            px[i] = alpha ? Math.round(r / (a / 255)) : 0;
            px[i + 1] = alpha ? Math.round(g / (a / 255)) : 0;
            px[i + 2] = alpha ? Math.round(b / (a / 255)) : 0;
            px[i + 3] = Math.round(alpha);
        }
    }
    return png(size, size, px);
}

function roundedSquare(x, y, size, r) {
    const cx = Math.min(Math.max(x, r), size - r);
    const cy = Math.min(Math.max(y, r), size - r);
    return Math.hypot(x - cx, y - cy) <= r;
}

function mix(a, b, t) {
    return [0, 1, 2].map((k) => Math.round(a[k] + (b[k] - a[k]) * t));
}

// ---------- PNG schreiben ----------

const CRC_TABLE = Array.from({ length: 256 }, (_, n) => {
    let c = n;
    for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    return c >>> 0;
});

function crc32(buf) {
    let c = 0xffffffff;
    for (const byte of buf) c = CRC_TABLE[(c ^ byte) & 0xff] ^ (c >>> 8);
    return (c ^ 0xffffffff) >>> 0;
}

function chunk(type, data) {
    const len = Buffer.alloc(4);
    len.writeUInt32BE(data.length);
    const body = Buffer.concat([Buffer.from(type, "ascii"), data]);
    const crc = Buffer.alloc(4);
    crc.writeUInt32BE(crc32(body));
    return Buffer.concat([len, body, crc]);
}

function png(width, height, rgba) {
    const ihdr = Buffer.alloc(13);
    ihdr.writeUInt32BE(width, 0);
    ihdr.writeUInt32BE(height, 4);
    ihdr[8] = 8;  // Bit pro Kanal
    ihdr[9] = 6;  // RGBA
    const raw = Buffer.alloc((width * 4 + 1) * height);
    for (let y = 0; y < height; y++) {
        raw[y * (width * 4 + 1)] = 0; // Filter: keiner
        Buffer.from(rgba.buffer, y * width * 4, width * 4).copy(raw, y * (width * 4 + 1) + 1);
    }
    return Buffer.concat([
        Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]),
        chunk("IHDR", ihdr),
        chunk("IDAT", deflateSync(raw, { level: 9 })),
        chunk("IEND", Buffer.alloc(0))
    ]);
}

mkdirSync(OUT, { recursive: true });
const files = {
    "icon-192.png": render(192),
    "icon-512.png": render(512),
    "icon-maskable-512.png": render(512, { maskable: true, scale: 0.8 }),
    "apple-touch-icon.png": render(180, { maskable: true, scale: 0.85 }), // iOS rundet selbst ab
    "favicon-32.png": render(32)
};
for (const [name, data] of Object.entries(files)) {
    writeFileSync(join(OUT, name), data);
    console.log(`${name.padEnd(24)} ${data.length} Bytes`);
}
