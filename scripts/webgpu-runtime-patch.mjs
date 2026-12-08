import { createHash } from 'node:crypto';

function requirePinnedRuntime(source, version, expected) {
    if (version !== '0.5.2' || createHash('sha256').update(source).digest('hex') !== expected) {
        throw new Error('Review the WebGPU runtime adaptations before upgrading the runtime.');
    }
}

// An explicitly unencoded 206 has the same byte offsets as one with no
// encoding header. Skip size inference for actual content codings as before.
function patchRangeSize(source) {
    const lookup = /!(\w+)\.headers\.has\("Content-Encoding"\)/g;
    if ([...source.matchAll(lookup)].length !== 1) throw new Error('WebGPU range size anchor changed.');
    return source.replace(lookup, (_match, response) =>
        `(${response}.headers.get("Content-Encoding")??"identity").trim().toLowerCase()==="identity"`);
}

export function patchWebGpuDecodeWorker(source, version) {
    requirePinnedRuntime(source, version, 'cc9824cf4954bd8c26c706d0e3743e4cf7f84b66bcd78ffe4c0fff2f069fb356');
    return patchRangeSize(source);
}

// The published embedding API cannot request a video-only route. Reserve -1 as
// an explicit audio-off ordinal, so the engine negotiates against video metadata
// only. Its existing no-audio route then skips audio decoding and output.
// HDR output also needs an HDR tone-map target. The embedding defaults to a
// 100-nit SDR target even with its float canvas enabled. Keep the target local
// to each player, including subsequent static-metadata updates and audio routes.
// Keep these adaptations version-locked and fail preparation if upstream changes.
export function patchWebGpuRuntime(source, version) {
    requirePinnedRuntime(source, version, '57a43a5335dbe0bbf733627fa5cc507f142278509779275cc9c5a99cc6845ea0');
    const anchor = 'let ee=WV(q),te=I.audioOrdinal??';
    if (source.split(anchor).length !== 2) throw new Error('WebGPU audio selection anchor changed.');
    let patched = source.replace(anchor, 'I.audioOrdinal===-1&&(q={...q,MediaStreams:q.MediaStreams.filter(re=>re.Type!=="Audio")});' + anchor);
    // Finding the last packet can scan the whole Matroska/WebM file when it
    // lacks a usable index. Open with the header duration or an unknown duration.
    const duration = 'let o=await e.computeDuration().catch(()=>null)';
    if (patched.split(duration).length !== 2) throw new Error('WebGPU duration probe anchor changed.');
    patched = patched.replace(duration, 'let o=await (n==="mkv"||n==="webm"?e.getDurationFromMetadata():e.computeDuration()).catch(()=>null)');
    const factory = 'function Wxe(r,e){';
    const configuration = 'createHDRRenderConfiguration:zV';
    const setter = 'setHDROutput:I=>S.setHDROutputEnabled(I)';
    const statistics = 'toneMapped:ee.mode==="hdr-to-sdr",';
    if (patched.split(factory).length !== 2 || patched.split(configuration).length !== 3
        || patched.split(setter).length !== 2 || patched.split(statistics).length !== 2) {
        throw new Error('WebGPU HDR configuration anchors changed.');
    }
    patched = patched.replace(factory, factory + `
        let navigatorHdrPeakNits = 0;
        const navigatorHdrConfiguration = inputPeak => {
            const configuration = zV(inputPeak);
            if (navigatorHdrPeakNits > 0) configuration.settings = {
                ...configuration.settings,
                toneMapping: { ...configuration.settings.toneMapping, outputPeakNits: navigatorHdrPeakNits }
            };
            return configuration;
        };
    `).replaceAll(configuration, 'createHDRRenderConfiguration:navigatorHdrConfiguration')
        .replace(setter, `setHDROutput:(enabled,peakNits=1000)=>{
            navigatorHdrPeakNits = enabled ? (Number.isFinite(peakNits) ? Math.max(203,Math.min(10000,peakNits)) : 1000) : 0;
            return S.setHDROutputEnabled(enabled);
        }`)
        .replace(statistics, statistics + 'hdrOutput:S.executorPlan?.output?.format==="rgba16float"&&S.executorPlan?.output?.toneMapping==="extended",');
    // The runtime bundles its own Mediabunny copy, and the app also imports
    // Mediabunny for previews and metadata. The copies never share objects,
    // so their shared "loaded" flag only logs a false duplicate warning.
    const duplicate = /globalThis\[(\w+)\]&&\$\._error\(`\[WARNING\]\nMediabunny was loaded twice\.[^`]*`\);globalThis\[\1\]=!0;/g;
    if ([...patched.matchAll(duplicate)].length !== 1) throw new Error('WebGPU Mediabunny load flag anchor changed.');
    patched = patched.replace(duplicate, '');
    const cacheKey = 'cacheKey:"d74876e4b31b9cdf"';
    if (patched.split(cacheKey).length !== 2) throw new Error('WebGPU asset cache key anchor changed.');
    return patchRangeSize(patched).replace(cacheKey, `cacheKey:"d74876e4b31b9cdf-${version}-navigator-range"`);
}
