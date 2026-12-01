// Asset maintenance only. Run with Node.js and sharp available.
const fs = require("node:fs/promises");
const path = require("node:path");
const sharp = require("sharp");

const assets = path.resolve(__dirname, "../src/main/resources/assets/dash-client");
const source = path.join(assets, "icons/lucide");
const resolutions = [16, 32, 64];
const columns = 5;
const gutter = 2;

async function buildAtlas() {
    const layout = await fs.readFile(path.join(source, "atlas-layout.txt"), "utf8");
    const icons = layout.trim().split(/\r?\n/).map(line => line.split(" ")[1]);
    const vectors = await Promise.all(icons.map(name => fs.readFile(path.join(source, name + ".svg"))));

    const rows = Math.ceil(icons.length / columns);
    const atlasWidth = columns * (resolutions.at(-1) + 2 * gutter);
    const atlasHeight = rows * resolutions.reduce((total, size) => total + size + 2 * gutter, 0);
    // White RGB even outside the stroke prevents dark fringes after linear sampling.
    const pixels = Buffer.alloc(atlasWidth * atlasHeight * 4, 255);
    for (let offset = 3; offset < pixels.length; offset += 4) {
        pixels[offset] = 0;
    }

    let top = 0;
    for (const resolution of resolutions) {
        const tile = resolution + 2 * gutter;
        const density = 72 * resolution / 24;
        for (const [index, svg] of vectors.entries()) {
            const alpha = await sharp(svg, {density}).extractChannel("alpha").raw().toBuffer();
            const left = index % columns * tile + gutter;
            const y = top + Math.floor(index / columns) * tile + gutter;
            for (let row = 0; row < resolution; row++) {
                for (let column = 0; column < resolution; column++) {
                    const offset = ((y + row) * atlasWidth + left + column) * 4 + 3;
                    pixels[offset] = alpha[row * resolution + column];
                }
            }
        }
        top += rows * tile;
    }

    await sharp(pixels, {
        raw: {width: atlasWidth, height: atlasHeight, channels: 4},
    }).png().toFile(path.join(assets, "textures/gui/lucide_icons.png"));
}

buildAtlas().catch(error => {
    console.error(error);
    process.exitCode = 1;
});
