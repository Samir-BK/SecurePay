export const historyKeys = {
  payments: (owner: string) => ['payments', owner] as const,
  paymentPage: (owner: string, page: number, size: number) =>
    ['payments', owner, 'list', page, size] as const,
  payment: (owner: string, id: string) => ['payments', owner, 'detail', id] as const,
  transactions: (owner: string) => ['transactions', owner] as const,
  transactionPage: (owner: string, id: string, page: number, size: number) =>
    ['transactions', owner, id, page, size] as const,
}
