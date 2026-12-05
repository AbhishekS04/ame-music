/** Mobile displayLarge page title (34px Bold, -0.5px tracking). */
export function PageHeader({ title }: { title: string }) {
  return (
    <div className="mx-(--body-gutter) pt-2 pb-3">
      <h1 className="type-display-large tracking-[-0.5px] text-balance text-primary">{title}</h1>
    </div>
  );
}
