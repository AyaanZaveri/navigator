import type { SVGProps } from "react";

/**
 * The Allow CORS toolbar mark (a "C" and three dots), redrawn as a vector so
 * it takes the color of the text around it.
 */
export function AllowCorsIcon(props: SVGProps<SVGSVGElement>) {
  return (
    <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 32 32" fill="currentColor" aria-hidden="true" {...props}>
      <path d="M15.25 10V8.75a5 5 0 0 0-10 0v14.5a5 5 0 0 0 10 0V22" fill="none" stroke="currentColor" strokeWidth={5.5} />
      <circle cx={26.5} cy={8} r={3} />
      <circle cx={26.5} cy={16} r={3} />
      <circle cx={26.5} cy={24} r={3} />
    </svg>
  );
}
