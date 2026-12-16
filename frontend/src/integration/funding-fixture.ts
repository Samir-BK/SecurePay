export interface FundingFixture {
  adminToken: string
  customerToken: string
  destinationId: string
  frozenId: string
  pendingId: string
  pendingKey: string
}
declare module 'vitest' {
  export interface ProvidedContext {
    fundingFixture: FundingFixture
  }
}
