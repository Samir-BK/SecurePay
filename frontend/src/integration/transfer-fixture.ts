export interface TransferFixture {
  senderToken: string
  recipientToken: string
  pendingId: string
  sourceId: string
  destinationId: string
}
declare module 'vitest' {
  export interface ProvidedContext {
    transferFixture: TransferFixture
  }
}
