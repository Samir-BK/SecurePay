export function DateTime({ value }: { value: string }) {
  return (
    <time dateTime={value}>
      {new Date(value).toLocaleString('en-IE', { dateStyle: 'medium', timeStyle: 'medium' })}
    </time>
  )
}
