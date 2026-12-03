/** Bare-metal WebGPU thumbnail renderer using zero-copy VideoFrame import,
 * GPU bilinear downscaling, and HDR highlight compression with 2D fallback. */

const THUMBNAIL_SHADER = /* wgsl */ `
struct Uniforms {
    hdrMode: u32,
    rotation: u32,
    _pad0: u32,
    _pad1: u32,
};

@group(0) @binding(0) var frameSampler: sampler;
@group(0) @binding(1) var frameTexture: texture_external;
@group(0) @binding(2) var<uniform> uniforms: Uniforms;

struct VertexOut {
    @builtin(position) position: vec4<f32>,
    @location(0) uv: vec2<f32>,
};

@vertex
fn vsMain(@builtin(vertex_index) idx: u32) -> VertexOut {
    // Full-screen triangle covering clip space [-1, 1] without a vertex buffer.
    var positions = array<vec2<f32>, 3>(
        vec2<f32>(-1.0, -1.0),
        vec2<f32>(3.0, -1.0),
        vec2<f32>(-1.0, 3.0),
    );
    var uvs = array<vec2<f32>, 3>(
        vec2<f32>(0.0, 1.0),
        vec2<f32>(2.0, 1.0),
        vec2<f32>(0.0, -1.0),
    );
    var out: VertexOut;
    out.position = vec4<f32>(positions[idx], 0.0, 1.0);
    out.uv = uvs[idx];
    return out;
}

fn rotateUv(uv: vec2<f32>, rot: u32) -> vec2<f32> {
    if (rot == 90u) {
        return vec2<f32>(uv.y, 1.0 - uv.x);
    }
    if (rot == 180u) {
        return vec2<f32>(1.0 - uv.x, 1.0 - uv.y);
    }
    if (rot == 270u) {
        return vec2<f32>(1.0 - uv.y, uv.x);
    }
    return uv;
}

fn srgbToLinear(c: vec3<f32>) -> vec3<f32> {
    let low = c / 12.92;
    let high = pow(max((c + 0.055) / 1.055, vec3<f32>(0.0)), vec3<f32>(2.4));
    return select(high, low, c <= vec3<f32>(0.04045));
}

fn linearToSrgb(c: vec3<f32>) -> vec3<f32> {
    let clamped = max(c, vec3<f32>(0.0));
    let low = clamped * 12.92;
    let high = 1.055 * pow(clamped, vec3<f32>(1.0 / 2.4)) - 0.055;
    return clamp(select(high, low, clamped <= vec3<f32>(0.0031308)), vec3<f32>(0.0), vec3<f32>(1.0));
}

fn toneMapAces(x: vec3<f32>) -> vec3<f32> {
    let a = 2.51;
    let b = 0.03;
    let c = 2.43;
    let d = 0.59;
    let e = 0.14;
    return clamp((x * (a * x + b)) / (x * (c * x + d) + e), vec3<f32>(0.0), vec3<f32>(1.0));
}

@fragment
fn fsMain(in: VertexOut) -> @location(0) vec4<f32> {
    let uv = rotateUv(in.uv, uniforms.rotation);
    let sampled = textureSampleBaseClampToEdge(frameTexture, frameSampler, uv).rgb;
    if (uniforms.hdrMode == 1u) {
        // Compress extended highlights from PQ/HLG external frames into SDR sRGB.
        let linear = srgbToLinear(sampled);
        let mapped = toneMapAces(linear * 1.15);
        return vec4<f32>(linearToSrgb(mapped), 1.0);
    }
    return vec4<f32>(clamp(sampled, vec3<f32>(0.0), vec3<f32>(1.0)), 1.0);
}
`;

type GpuState = {
    device: GPUDevice;
    pipeline: GPURenderPipeline;
    bindGroupLayout: GPUBindGroupLayout;
    sampler: GPUSampler;
    uniformBuffer: GPUBuffer;
    format: ReturnType<GPU['getPreferredCanvasFormat']>;
    canvas: OffscreenCanvas;
    context: GPUCanvasContext;
    configuredWidth: number;
    configuredHeight: number;
    lost: boolean;
};

let sharedGpuPromise: Promise<GpuState | null> | null = null;

async function acquireGpu(width: number, height: number): Promise<GpuState | null> {
    if (typeof navigator === 'undefined' || !('gpu' in navigator) || typeof OffscreenCanvas === 'undefined') return null;
    if (sharedGpuPromise) {
        const existing = await sharedGpuPromise;
        if (existing && !existing.lost) return existing;
        sharedGpuPromise = null;
    }
    sharedGpuPromise = (async () => {
        try {
            const gpu = (navigator as Navigator & { gpu: GPU }).gpu;
            const adapter = await gpu.requestAdapter({ powerPreference: 'high-performance' })
                ?? await gpu.requestAdapter();
            if (!adapter) return null;
            const device = await adapter.requestDevice();
            const format = gpu.getPreferredCanvasFormat();
            const canvas = new OffscreenCanvas(width, height);
            const context = canvas.getContext('webgpu') as GPUCanvasContext | null;
            if (!context) { device.destroy(); return null; }
            const shaderModule = device.createShaderModule({ code: THUMBNAIL_SHADER });
            const bindGroupLayout = device.createBindGroupLayout({
                entries: [
                    { binding: 0, visibility: GPUShaderStage.FRAGMENT, sampler: { type: 'filtering' } },
                    { binding: 1, visibility: GPUShaderStage.FRAGMENT, externalTexture: {} },
                    { binding: 2, visibility: GPUShaderStage.FRAGMENT, buffer: { type: 'uniform' } },
                ],
            });
            const pipeline = device.createRenderPipeline({
                layout: device.createPipelineLayout({ bindGroupLayouts: [bindGroupLayout] }),
                vertex: { module: shaderModule, entryPoint: 'vsMain' },
                fragment: { module: shaderModule, entryPoint: 'fsMain', targets: [{ format }] },
                primitive: { topology: 'triangle-list' },
            });
            const sampler = device.createSampler({ magFilter: 'linear', minFilter: 'linear' });
            const uniformBuffer = device.createBuffer({
                size: 16,
                usage: GPUBufferUsage.UNIFORM | GPUBufferUsage.COPY_DST,
            });
            context.configure({ device, format, usage: GPUTextureUsage.RENDER_ATTACHMENT, alphaMode: 'opaque' });
            const state: GpuState = {
                device, pipeline, bindGroupLayout, sampler, uniformBuffer, format,
                canvas, context, configuredWidth: width, configuredHeight: height, lost: false,
            };
            void device.lost.then(() => { state.lost = true; });
            return state;
        } catch {
            return null;
        }
    })();
    return sharedGpuPromise;
}

export class WebGpuThumbnailRenderer {
    private canvas2d?: OffscreenCanvas | HTMLCanvasElement;
    private ctx2d?: OffscreenCanvasRenderingContext2D | CanvasRenderingContext2D | null;
    private uniformData = new Uint32Array(4);
    private gpuDisabled = false;
    private lastBackend: 'webgpu' | '2d' = '2d';

    get backend() { return this.lastBackend; }

    async warm(width: number, height: number) {
        if (!this.gpuDisabled) await acquireGpu(width, height);
    }

    async renderToBlob(frame: VideoFrame, width: number, height: number, rotation = 0, quality = 0.72): Promise<Blob | null> {
        const w = Math.max(1, Math.round(width));
        const h = Math.max(1, Math.round(height));
        const normalizedRot = ((rotation % 360) + 360) % 360;
        if (!this.gpuDisabled) {
            const gpu = await acquireGpu(w, h);
            if (gpu && !gpu.lost) {
                try {
                    if (gpu.configuredWidth !== w || gpu.configuredHeight !== h) {
                        gpu.canvas.width = w;
                        gpu.canvas.height = h;
                        gpu.context.configure({
                            device: gpu.device,
                            format: gpu.format,
                            usage: GPUTextureUsage.RENDER_ATTACHMENT,
                            alphaMode: 'opaque',
                        });
                        gpu.configuredWidth = w;
                        gpu.configuredHeight = h;
                    }
                    const transfer = frame.colorSpace?.transfer as string | null | undefined;
                    const isHdr = transfer === 'pq' || transfer === 'hlg' || transfer === 'smpte2084' || transfer === 'arib-std-b67';
                    this.uniformData[0] = isHdr ? 1 : 0;
                    this.uniformData[1] = normalizedRot;
                    gpu.device.queue.writeBuffer(gpu.uniformBuffer, 0, this.uniformData);
                    const externalTexture = gpu.device.importExternalTexture({ source: frame });
                    const bindGroup = gpu.device.createBindGroup({
                        layout: gpu.bindGroupLayout,
                        entries: [
                            { binding: 0, resource: gpu.sampler },
                            { binding: 1, resource: externalTexture },
                            { binding: 2, resource: { buffer: gpu.uniformBuffer } },
                        ],
                    });
                    const encoder = gpu.device.createCommandEncoder();
                    const pass = encoder.beginRenderPass({
                        colorAttachments: [{
                            view: gpu.context.getCurrentTexture().createView(),
                            loadOp: 'clear',
                            clearValue: { r: 0, g: 0, b: 0, a: 1 },
                            storeOp: 'store',
                        }],
                    });
                    pass.setPipeline(gpu.pipeline);
                    pass.setBindGroup(0, bindGroup);
                    pass.draw(3);
                    pass.end();
                    gpu.device.queue.submit([encoder.finish()]);
                    const blob = await gpu.canvas.convertToBlob({ type: 'image/jpeg', quality });
                    if (blob && blob.size > 0) {
                        this.lastBackend = 'webgpu';
                        return blob;
                    }
                } catch {
                    // Fall back to 2D canvas if importExternalTexture rejects a pixel format.
                }
            } else {
                this.gpuDisabled = true;
            }
        }
        return this.render2d(frame, w, h, normalizedRot, quality);
    }

    private async render2d(frame: VideoFrame, w: number, h: number, rotation: number, quality: number): Promise<Blob | null> {
        this.lastBackend = '2d';
        if (!this.canvas2d) {
            this.canvas2d = typeof OffscreenCanvas !== 'undefined'
                ? new OffscreenCanvas(w, h)
                : document.createElement('canvas');
            this.ctx2d = this.canvas2d.getContext('2d', { alpha: false, colorSpace: 'srgb' }) as
                OffscreenCanvasRenderingContext2D | CanvasRenderingContext2D | null;
        }
        if (this.canvas2d.width !== w) this.canvas2d.width = w;
        if (this.canvas2d.height !== h) this.canvas2d.height = h;
        const ctx = this.ctx2d;
        if (!ctx) return null;
        if (rotation !== 0) {
            ctx.save();
            ctx.translate(w / 2, h / 2);
            ctx.rotate((rotation * Math.PI) / 180);
            const swap = rotation === 90 || rotation === 270;
            ctx.drawImage(frame, swap ? -h / 2 : -w / 2, swap ? -w / 2 : -h / 2, swap ? h : w, swap ? w : h);
            ctx.restore();
        } else {
            ctx.drawImage(frame, 0, 0, w, h);
        }
        if ('convertToBlob' in this.canvas2d) {
            return this.canvas2d.convertToBlob({ type: 'image/jpeg', quality });
        }
        return new Promise<Blob | null>(resolve => (this.canvas2d as HTMLCanvasElement).toBlob(resolve, 'image/jpeg', quality));
    }
}
