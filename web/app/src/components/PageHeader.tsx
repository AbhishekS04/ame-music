/** Mobile displayLarge page title (34px Bold, -0.5px tracking). */
export function PageHeader({ title, contained }: { title: string; contained?: boolean }) {
  return (
    <div className={contained ? 'mx-auto w-full max-w-[1160px] px-(--body-gutter) pt-2 pb-3' : 'mx-(--body-gutter) pt-2 pb-3'}>
      <h1 className="type-display-large tracking-[-0.5px] text-balance text-primary">{title}</h1>
    </div>
  );
}
