import { act, renderHook } from '@testing-library/react'
import { expect, it, vi } from 'vitest'
import { z } from 'zod'
import { useZodForm } from './useZodForm'

it('connects schema validation and parsed output to React Hook Form', async () => {
  const schema = z.object({ label: z.string().trim().min(1) })
  const onValid = vi.fn<(values: { label: string }) => void>()
  const { result } = renderHook(() => useZodForm(schema, { defaultValues: { label: '' } }))

  await act(async () => {
    await result.current.handleSubmit(onValid)()
  })
  expect(onValid).not.toHaveBeenCalled()

  act(() => {
    result.current.setValue('label', ' ready ')
  })
  await act(async () => {
    await result.current.handleSubmit(onValid)()
  })
  expect(onValid).toHaveBeenCalledWith({ label: 'ready' }, undefined)
})
