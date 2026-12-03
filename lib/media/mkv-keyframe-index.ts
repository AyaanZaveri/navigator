import type { BoundedRangeReader } from './range-preview-frames';

const ID_EBML = 0x1a45dfa3;
const ID_SEGMENT = 0x18538067;
const ID_SEEK_HEAD = 0x114d9b74;
const ID_SEEK = 0x4dbb;
const ID_SEEK_ID = 0x53ab;
const ID_SEEK_POSITION = 0x53ac;
const ID_INFO = 0x1549a966;
const ID_TIMESTAMP_SCALE = 0x2ad7b1;
const ID_TRACKS = 0x1654ae6b;
const ID_TRACK_ENTRY = 0xae;
const ID_TRACK_NUMBER = 0xd7;
const ID_TRACK_TYPE = 0x83;
const ID_CONTENT_ENCODINGS = 0x6d80;
const ID_CONTENT_ENCODING = 0x6240;
const ID_CONTENT_COMPRESSION = 0x5034;
const ID_CONTENT_COMP_ALGO = 0x4254;
const ID_CONTENT_COMP_SETTINGS = 0x4255;
const ID_CUES = 0x1c53bb6b;
const ID_CUE_POINT = 0xbb;
const ID_CUE_TIME = 0xb3;
const ID_CUE_TRACK_POSITIONS = 0xb7;
const ID_CUE_TRACK = 0xf7;
const ID_CUE_CLUSTER_POSITION = 0xf1;
const ID_CUE_RELATIVE_POSITION = 0xf0;
const ID_CLUSTER = 0x1f43b675;
const ID_CLUSTER_TIMESTAMP = 0xe7;
const ID_SIMPLE_BLOCK = 0xa3;
const ID_BLOCK_GROUP = 0xa0;
const ID_BLOCK = 0xa1;

const MAX_CLUSTER_SCAN_BYTES = 2 * 1024 * 1024;
const INITIAL_CLUSTER_READ_BYTES = 256 * 1024;
const UNKNOWN_SIZE = -1;

export type MkvCue = {
    timestamp: number;
    clusterOffset: number;
    relativeOffset: number;
};

type VintResult = { value: number; length: number };

function readElementId(bytes: Uint8Array, pos: number, end: number): VintResult | null {
    if (pos >= end) return null;
    const first = bytes[pos];
    if (first === 0) return null;
    let length = 1;
    let mask = 0x80;
    while (length <= 4 && (first & mask) === 0) {
        mask >>= 1;
        length++;
    }
    if (length > 4 || pos + length > end) return null;
    let value = 0;
    for (let i = 0; i < length; i++) value = value * 256 + bytes[pos + i];
    return { value, length };
}

function readVintSize(bytes: Uint8Array, pos: number, end: number): VintResult | null {
    if (pos >= end) return null;
    const first = bytes[pos];
    if (first === 0) return null;
    let length = 1;
    let mask = 0x80;
    while (length <= 8 && (first & mask) === 0) {
        mask >>= 1;
        length++;
    }
    if (length > 8 || pos + length > end) return null;
    let value = first & (mask - 1);
    let allOnes = value === (mask - 1);
    for (let i = 1; i < length; i++) {
        const b = bytes[pos + i];
        if (b !== 0xff) allOnes = false;
        value = value * 256 + b;
    }
    if (allOnes) return { value: UNKNOWN_SIZE, length };
    return { value, length };
}

function readUint(bytes: Uint8Array, pos: number, length: number): number {
    let value = 0;
    for (let i = 0; i < length; i++) value = value * 256 + bytes[pos + i];
    return value;
}

function parseElements(bytes: Uint8Array, start: number, end: number, visitor: (_id: number, _dataStart: number, _dataEnd: number) => boolean | void) {
    let pos = start;
    while (pos < end) {
        const id = readElementId(bytes, pos, end);
        if (!id) break;
        const size = readVintSize(bytes, pos + id.length, end);
        if (!size) break;
        const dataStart = pos + id.length + size.length;
        const dataEnd = size.value === UNKNOWN_SIZE ? end : Math.min(end, dataStart + size.value);
        if (visitor(id.value, dataStart, dataEnd) === false) break;
        if (size.value === UNKNOWN_SIZE || dataEnd <= pos) break;
        pos = dataEnd;
    }
}

/** Bare-metal Matroska/WebM Cues index and single-keyframe reader.
 * Reads only the Cluster header + first video keyframe (~100-256 KB) instead of
 * downloading entire multi-megabyte Clusters for one seek-bar thumbnail. */
export class MkvKeyframeIndex {
    readonly cues: MkvCue[];
    private reader: BoundedRangeReader;
    private fileSize: number;
    private videoTrackNumber: number;
    private timestampScale: number;
    private strippedHeader: Uint8Array | null;

    private constructor(
        reader: BoundedRangeReader,
        fileSize: number,
        videoTrackNumber: number,
        timestampScale: number,
        strippedHeader: Uint8Array | null,
        cues: MkvCue[],
    ) {
        this.reader = reader;
        this.fileSize = fileSize;
        this.videoTrackNumber = videoTrackNumber;
        this.timestampScale = timestampScale;
        this.strippedHeader = strippedHeader;
        this.cues = cues;
    }

    static async open(reader: BoundedRangeReader): Promise<MkvKeyframeIndex | null> {
        const fileSize = await reader.getSize();
        if (fileSize < 64) return null;
        const headLen = Math.min(fileSize, 128 * 1024);
        const head = await reader.read(0, headLen);
        const ebmlId = readElementId(head, 0, head.length);
        if (!ebmlId || ebmlId.value !== ID_EBML) return null;
        const ebmlSize = readVintSize(head, ebmlId.length, head.length);
        if (!ebmlSize || ebmlSize.value === UNKNOWN_SIZE) return null;
        const segPos = ebmlId.length + ebmlSize.length + ebmlSize.value;
        const segId = readElementId(head, segPos, head.length);
        if (!segId || segId.value !== ID_SEGMENT) return null;
        const segSize = readVintSize(head, segPos + segId.length, head.length);
        if (!segSize) return null;
        const segmentDataStart = segPos + segId.length + segSize.length;

        let timestampScale = 1_000_000;
        let videoTrackNumber: number | null = null;
        let strippedHeader: Uint8Array | null = null;
        let unsupportedCompression = false;
        let cuesOffset: number | null = null;
        let infoOffset: number | null = null;
        let tracksOffset: number | null = null;

        const parseSeekHead = (buf: Uint8Array, start: number, end: number) => {
            parseElements(buf, start, end, (id, ds, de) => {
                if (id !== ID_SEEK) return;
                let seekId: number | null = null;
                let seekPos: number | null = null;
                parseElements(buf, ds, de, (cid, cds, cde) => {
                    if (cid === ID_SEEK_ID && cde - cds >= 1 && cde - cds <= 4) seekId = readUint(buf, cds, cde - cds);
                    else if (cid === ID_SEEK_POSITION && cde - cds >= 1 && cde - cds <= 8) seekPos = readUint(buf, cds, cde - cds);
                });
                if (seekId === null || seekPos === null) return;
                const abs = segmentDataStart + seekPos;
                if (seekId === ID_CUES && cuesOffset === null) cuesOffset = abs;
                else if (seekId === ID_INFO && infoOffset === null) infoOffset = abs;
                else if (seekId === ID_TRACKS && tracksOffset === null) tracksOffset = abs;
            });
        };

        const parseInfo = (buf: Uint8Array, start: number, end: number) => {
            parseElements(buf, start, end, (id, ds, de) => {
                if (id === ID_TIMESTAMP_SCALE && de - ds >= 1 && de - ds <= 8) {
                    timestampScale = readUint(buf, ds, de - ds);
                }
            });
        };

        const parseTracks = (buf: Uint8Array, start: number, end: number) => {
            parseElements(buf, start, end, (id, ds, de) => {
                if (id !== ID_TRACK_ENTRY || videoTrackNumber !== null) return;
                let num: number | null = null;
                let type: number | null = null;
                let header: Uint8Array | null = null;
                let badComp = false;
                parseElements(buf, ds, de, (cid, cds, cde) => {
                    if (cid === ID_TRACK_NUMBER && cde - cds <= 4) num = readUint(buf, cds, cde - cds);
                    else if (cid === ID_TRACK_TYPE && cde - cds === 1) type = buf[cds];
                    else if (cid === ID_CONTENT_ENCODINGS) {
                        parseElements(buf, cds, cde, (eid, eds, ede) => {
                            if (eid !== ID_CONTENT_ENCODING) return;
                            parseElements(buf, eds, ede, (ceid, ceds, cede) => {
                                if (ceid !== ID_CONTENT_COMPRESSION) return;
                                let algo = 0;
                                let settings: Uint8Array | null = null;
                                parseElements(buf, ceds, cede, (aid, ads, ade) => {
                                    if (aid === ID_CONTENT_COMP_ALGO && ade - ads <= 4) algo = readUint(buf, ads, ade - ads);
                                    else if (aid === ID_CONTENT_COMP_SETTINGS) settings = buf.slice(ads, ade);
                                });
                                if (algo === 3 && settings) header = settings;
                                else badComp = true;
                            });
                        });
                    }
                });
                if (type === 1 && num !== null) {
                    videoTrackNumber = num;
                    strippedHeader = header;
                    unsupportedCompression = badComp;
                }
            });
        };

        // Scan top-level elements already present inside the initial 128 KB header.
        let pos = segmentDataStart;
        while (pos < head.length) {
            const id = readElementId(head, pos, head.length);
            if (!id) break;
            const size = readVintSize(head, pos + id.length, head.length);
            if (!size) break;
            const dataStart = pos + id.length + size.length;
            if (id.value === ID_CLUSTER) break;
            if (size.value === UNKNOWN_SIZE) break;
            const dataEnd = dataStart + size.value;
            if (dataEnd > head.length) {
                if (id.value === ID_CUES && cuesOffset === null) cuesOffset = pos;
                else if (id.value === ID_INFO && infoOffset === null) infoOffset = pos;
                else if (id.value === ID_TRACKS && tracksOffset === null) tracksOffset = pos;
                break;
            }
            if (id.value === ID_SEEK_HEAD) parseSeekHead(head, dataStart, dataEnd);
            else if (id.value === ID_INFO) parseInfo(head, dataStart, dataEnd);
            else if (id.value === ID_TRACKS) parseTracks(head, dataStart, dataEnd);
            else if (id.value === ID_CUES && cuesOffset === null) cuesOffset = pos;
            pos = dataEnd;
        }

        const readElementBuffer = async (offset: number, maxBytes: number): Promise<Uint8Array | null> => {
            if (offset < 0 || offset + 12 > fileSize) return null;
            const probe = await reader.read(offset, Math.min(fileSize, offset + 16));
            const id = readElementId(probe, 0, probe.length);
            if (!id) return null;
            const size = readVintSize(probe, id.length, probe.length);
            if (!size || size.value === UNKNOWN_SIZE || size.value > maxBytes) return null;
            const total = id.length + size.length + size.value;
            if (offset + total > fileSize) return null;
            const full = await reader.read(offset, offset + total);
            return full.subarray(id.length + size.length);
        };

        if (videoTrackNumber === null && tracksOffset !== null) {
            const buf = await readElementBuffer(tracksOffset, 1024 * 1024);
            if (buf) parseTracks(buf, 0, buf.length);
        }
        if (infoOffset !== null && timestampScale === 1_000_000) {
            const buf = await readElementBuffer(infoOffset, 256 * 1024);
            if (buf) parseInfo(buf, 0, buf.length);
        }
        if (videoTrackNumber === null || unsupportedCompression || cuesOffset === null) return null;

        const cuesBuf = await readElementBuffer(cuesOffset, 8 * 1024 * 1024);
        if (!cuesBuf) return null;

        const trackCues: MkvCue[] = [];
        const fallbackCues: MkvCue[] = [];
        const scaleSeconds = timestampScale / 1e9;
        parseElements(cuesBuf, 0, cuesBuf.length, (id, ds, de) => {
            if (id !== ID_CUE_POINT) return;
            let cueTime: number | null = null;
            let matchedPos: { cluster: number; rel: number } | null = null;
            let anyPos: { cluster: number; rel: number } | null = null;
            parseElements(cuesBuf, ds, de, (cid, cds, cde) => {
                if (cid === ID_CUE_TIME && cde - cds <= 8) {
                    cueTime = readUint(cuesBuf, cds, cde - cds);
                } else if (cid === ID_CUE_TRACK_POSITIONS) {
                    let track: number | null = null;
                    let cluster: number | null = null;
                    let rel = 0;
                    parseElements(cuesBuf, cds, cde, (pid, pds, pde) => {
                        if (pid === ID_CUE_TRACK && pde - pds <= 4) track = readUint(cuesBuf, pds, pde - pds);
                        else if (pid === ID_CUE_CLUSTER_POSITION && pde - pds <= 8) cluster = readUint(cuesBuf, pds, pde - pds);
                        else if (pid === ID_CUE_RELATIVE_POSITION && pde - pds <= 8) rel = readUint(cuesBuf, pds, pde - pds);
                    });
                    if (cluster !== null) {
                        const posEntry = { cluster: segmentDataStart + cluster, rel };
                        if (track === videoTrackNumber) matchedPos = posEntry;
                        else if (!anyPos) anyPos = posEntry;
                    }
                }
            });
            if (cueTime === null) return;
            const timestamp = cueTime * scaleSeconds;
            if (matchedPos) {
                const p = matchedPos as { cluster: number; rel: number };
                trackCues.push({ timestamp, clusterOffset: p.cluster, relativeOffset: p.rel });
            } else if (anyPos) {
                const p = anyPos as { cluster: number; rel: number };
                fallbackCues.push({ timestamp, clusterOffset: p.cluster, relativeOffset: p.rel });
            }
        });

        const cues = trackCues.length > 0 ? trackCues : fallbackCues;
        if (cues.length === 0) return null;
        cues.sort((a, b) => a.timestamp - b.timestamp);
        return new MkvKeyframeIndex(reader, fileSize, videoTrackNumber, timestampScale, strippedHeader, cues);
    }

    findCueIndex(time: number): number {
        const cues = this.cues;
        let lo = 0;
        let hi = cues.length - 1;
        let best = 0;
        while (lo <= hi) {
            const mid = (lo + hi) >>> 1;
            if (cues[mid].timestamp <= time + 0.001) {
                best = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return best;
    }

    async readKeyframe(cueIndex: number): Promise<{ timestamp: number; data: Uint8Array; nextCueTimestamp: number | null } | null> {
        const cue = this.cues[cueIndex];
        if (!cue || cue.clusterOffset < 0 || cue.clusterOffset + 12 >= this.fileSize) return null;

        const firstReadEnd = Math.min(this.fileSize, cue.clusterOffset + INITIAL_CLUSTER_READ_BYTES);
        let buf = await this.reader.read(cue.clusterOffset, firstReadEnd);
        const clusterId = readElementId(buf, 0, buf.length);
        if (!clusterId || clusterId.value !== ID_CLUSTER) return null;
        const clusterSize = readVintSize(buf, clusterId.length, buf.length);
        if (!clusterSize) return null;
        const clusterHeaderLen = clusterId.length + clusterSize.length;
        const clusterDataEnd = clusterSize.value === UNKNOWN_SIZE
            ? this.fileSize
            : Math.min(this.fileSize, cue.clusterOffset + clusterHeaderLen + clusterSize.value);

        const readBlockPayload = async (blockFileOffset: number, blockLength: number, isSimple: boolean): Promise<{ timestamp: number; data: Uint8Array } | null> => {
            if (blockLength < 5 || blockFileOffset + blockLength > this.fileSize) return null;
            const blockBuf = await this.reader.read(blockFileOffset, blockFileOffset + blockLength);
            const trackVint = readVintSize(blockBuf, 0, blockBuf.length);
            if (!trackVint || trackVint.value !== this.videoTrackNumber) return null;
            const headerLen = trackVint.length + 3;
            if (headerLen >= blockBuf.length) return null;
            const relTsRaw = (blockBuf[trackVint.length] << 8) | blockBuf[trackVint.length + 1];
            const relTs = relTsRaw >= 0x8000 ? relTsRaw - 0x10000 : relTsRaw;
            const flags = blockBuf[trackVint.length + 2];
            // Skip laced blocks (rare for video keyframes; Mediabunny fallback handles them).
            if ((flags & 0x06) !== 0) return null;
            // For SimpleBlock, require the keyframe bit (0x80).
            if (isSimple && (flags & 0x80) === 0) return null;
            const rawPayload = blockBuf.subarray(headerLen);
            let data: Uint8Array;
            if (this.strippedHeader) {
                data = new Uint8Array(this.strippedHeader.length + rawPayload.length);
                data.set(this.strippedHeader, 0);
                data.set(rawPayload, this.strippedHeader.length);
            } else {
                data = rawPayload;
            }
            return { timestamp: cue.timestamp + (relTs * this.timestampScale) / 1e9, data };
        };

        // Scan forward inside the Cluster until we hit the first video keyframe.
        let filePos = cue.clusterOffset + clusterHeaderLen;
        let clusterTimestamp = Math.round(cue.timestamp / (this.timestampScale / 1e9));
        let jumpedToRelative = false;
        const maxFilePos = Math.min(clusterDataEnd, cue.clusterOffset + MAX_CLUSTER_SCAN_BYTES);

        const ensureWindow = async (at: number, minBytes: number): Promise<{ window: Uint8Array; base: number } | null> => {
            if (at >= this.fileSize) return null;
            if (at >= cue.clusterOffset && at + minBytes <= cue.clusterOffset + buf.length) {
                return { window: buf, base: cue.clusterOffset };
            }
            const end = Math.min(this.fileSize, at + Math.max(minBytes, INITIAL_CLUSTER_READ_BYTES));
            const next = await this.reader.read(at, end);
            buf = next;
            return { window: next, base: at };
        };

        let windowBase = cue.clusterOffset;
        while (filePos < maxFilePos) {
            if (filePos < windowBase || filePos + 16 > windowBase + buf.length) {
                const win = await ensureWindow(filePos, 16);
                if (!win) break;
                buf = win.window;
                windowBase = win.base;
            }
            const rel = filePos - windowBase;
            const id = readElementId(buf, rel, buf.length);
            if (!id) break;
            const size = readVintSize(buf, rel + id.length, buf.length);
            if (!size || size.value === UNKNOWN_SIZE) break;
            const elemHeaderLen = id.length + size.length;
            const elemDataFilePos = filePos + elemHeaderLen;
            const elemEndFilePos = elemDataFilePos + size.value;

            if (id.value === ID_CLUSTER_TIMESTAMP && size.value >= 1 && size.value <= 8) {
                const tsBuf = await this.reader.read(elemDataFilePos, elemEndFilePos);
                clusterTimestamp = readUint(tsBuf, 0, tsBuf.length);
                if (!jumpedToRelative && cue.relativeOffset > 0) {
                    const target = cue.clusterOffset + clusterHeaderLen + cue.relativeOffset;
                    if (target > elemEndFilePos && target < clusterDataEnd) {
                        jumpedToRelative = true;
                        filePos = target;
                        continue;
                    }
                }
            } else if (id.value === ID_SIMPLE_BLOCK) {
                // Check track number & keyframe flag from just the first 8 bytes before reading payload.
                const peekEnd = Math.min(elemEndFilePos, elemDataFilePos + 12);
                const peek = await this.reader.read(elemDataFilePos, peekEnd);
                const tv = readVintSize(peek, 0, peek.length);
                if (tv && tv.value === this.videoTrackNumber && tv.length + 3 <= peek.length) {
                    const flags = peek[tv.length + 2];
                    if ((flags & 0x80) !== 0 && (flags & 0x06) === 0) {
                        const result = await readBlockPayload(elemDataFilePos, size.value, true);
                        if (result) {
                            const relTsRaw = (peek[tv.length] << 8) | peek[tv.length + 1];
                            const relTs = relTsRaw >= 0x8000 ? relTsRaw - 0x10000 : relTsRaw;
                            const ts = (clusterTimestamp + relTs) * (this.timestampScale / 1e9);
                            const nextCueTimestamp = cueIndex + 1 < this.cues.length ? this.cues[cueIndex + 1].timestamp : null;
                            return { timestamp: ts, data: result.data, nextCueTimestamp };
                        }
                    }
                }
            } else if (id.value === ID_BLOCK_GROUP && size.value <= 2 * 1024 * 1024) {
                const groupBuf = await this.reader.read(elemDataFilePos, elemEndFilePos);
                let blockOffsetInGroup: number | null = null;
                let blockLen = 0;
                parseElements(groupBuf, 0, groupBuf.length, (gid, gds, gde) => {
                    if (gid === ID_BLOCK && blockOffsetInGroup === null) {
                        blockOffsetInGroup = gds;
                        blockLen = gde - gds;
                    }
                });
                if (blockOffsetInGroup !== null) {
                    const result = await readBlockPayload(elemDataFilePos + blockOffsetInGroup, blockLen, false);
                    if (result) {
                        const nextCueTimestamp = cueIndex + 1 < this.cues.length ? this.cues[cueIndex + 1].timestamp : null;
                        return { timestamp: cue.timestamp, data: result.data, nextCueTimestamp };
                    }
                }
            }
            filePos = elemEndFilePos;
        }
        return null;
    }
}
