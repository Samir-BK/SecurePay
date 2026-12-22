export const reviewKeys = {
  root: (owner: string) => ['admin-reviews', owner] as const,
  list: (owner: string, filters: object, page: number, size: number) =>
    ['admin-reviews', owner, 'list', filters, page, size] as const,
  detail: (owner: string, id: string) => ['admin-reviews', owner, 'detail', id] as const,
  audits: (owner: string, filters: object, page: number, size: number) =>
    ['admin-reviews', owner, 'audits', filters, page, size] as const,
}
