import '@testing-library/jest-dom/vitest'
import { cleanup, configure } from '@testing-library/react'
import { afterEach } from 'vitest'

// Lazy route imports can exceed the default one-second wait on a busy machine.
configure({ asyncUtilTimeout: 3000 })

afterEach(cleanup)
