import type { NextConfig } from "next";

const nextConfig: NextConfig = {
  /* config options here */
  distDir: '.next',
  output: 'standalone',
  // Server Functions receive credentials. Next's dev logger prints their arguments by default.
  logging: { serverFunctions: false },
  // Explicit hostnames for temporary LAN/tunnel previews; no public wildcard.
  allowedDevOrigins: process.env.NAVIGATOR_DEV_ALLOWED_ORIGINS?.split(',').map((host) => host.trim()).filter(Boolean),
  // Signed desktop bundles are immutable; keep the bounded Next cache in memory.
  experimental: {
    agentUpgrade: "security",
    isrFlushToDisk: process.env.NAVIGATOR_DESKTOP !== '1',
  },
  turbopack: {
    root: process.cwd(),
  },
  images: {
    unoptimized: true,
  },
  // Navigator is a personal client, not a site to index. public/robots.txt,
  // vercel.json and the proxy turn crawlers away; this asks the rest not to
  // index or follow anything they reach.
  async headers() {
    return [
      {
        source: "/:path*",
        headers: [{ key: "X-Robots-Tag", value: "noindex, nofollow" }],
      },
    ];
  },
  async redirects() {
    return [
      {
        source: "/episode/:id*",
        destination: "/series/:id*",
        permanent: true,
      },
    ];
  },
};

export default nextConfig;
