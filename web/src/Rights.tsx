/** The copyright line at the foot of every page. */
export function Rights({ className = "rights" }: { className?: string }) {
  return <p className={className}>© {new Date().getFullYear()} Abdullahi Salami. All rights reserved.</p>;
}
