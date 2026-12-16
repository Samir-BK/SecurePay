export const adminKeys = {
  status: (admin: string) => ['admin-status', admin] as const,
  payments: (admin: string) => ['admin-payments', admin] as const,
  payment: (admin: string, id: string) => ['admin-payments', admin, 'detail', id] as const,
}
