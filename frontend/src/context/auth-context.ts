import { createContext } from 'react'
import type { LoginRequest, User } from '@/schemas/auth'
export interface AuthState {
  user: User | null
  busy: boolean
  expired: boolean
  login: (input: LoginRequest) => Promise<void>
  logout: () => void
}
export const AuthContext = createContext<AuthState | null>(null)
