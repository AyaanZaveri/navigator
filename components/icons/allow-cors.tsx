import type { SVGProps } from "react";

/**
 * The Allow CORS toolbar mark (a "C" and three dots), redrawn as a vector so
 * it takes the color of the text around it. The view box is cropped to the
 * mark, so its height can match the capital letters beside it.
 */
export function AllowCorsIcon(props: SVGProps<SVGSVGElement>) {
  return (
    <svg xmlns="http://www.w3.org/2000/svg" viewBox="2.5 1 27 30" fill="currentColor" aria-hidden="true" {...props}>
      <path d="M15.75 10V8.75a5.5 5.5 0 0 0-11 0v14.5a5.5 5.5 0 0 0 11 0V22" fill="none" stroke="currentColor" strokeWidth={4.5} />
      <circle cx={26.75} cy={8.25} r={2.75} />
      <circle cx={26.75} cy={16} r={2.75} />
      <circle cx={26.75} cy={23.75} r={2.75} />
    </svg>
  );
}
