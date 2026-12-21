import { Controller } from 'react-hook-form'
import Button from '@mui/material/Button'
import MenuItem from '@mui/material/MenuItem'
import Paper from '@mui/material/Paper'
import Stack from '@mui/material/Stack'
import TextField from '@mui/material/TextField'
import { auditFiltersSchema, reviewFiltersSchema } from '@/schemas/fraud-review'
import { useZodForm } from '@/hooks/useZodForm'
export function FraudReviewFilters({
  audit = false,
  initial,
  onApply,
}: {
  audit?: boolean
  initial: Record<string, string>
  onApply: (values: Record<string, string>) => void
}) {
  const schema = audit ? auditFiltersSchema : reviewFiltersSchema
  const {
    register,
    control,
    handleSubmit,
    reset,
    formState: { errors },
  } = useZodForm<Record<string, string>>(schema, { defaultValues: initial })
  const field = (name: string) => {
    const { ref, ...props } = register(name)
    return { ...props, inputRef: ref }
  }
  const select = audit ? 'action' : 'status'
  const choices = audit
    ? ['REVIEW_CREATED', 'REVIEW_BACKFILLED', 'REVIEW_APPROVED', 'REVIEW_REJECTED']
    : ['PENDING', 'APPROVED', 'REJECTED']
  const fields = audit
    ? [
        ['reviewId', 'Review ID'],
        ['paymentId', 'Payment ID'],
        ['actorId', 'Actor ID'],
        ['recordedFrom', 'Recorded from (ISO-8601)'],
        ['recordedTo', 'Recorded to (ISO-8601)'],
      ]
    : [
        ['paymentId', 'Payment ID'],
        ['reviewerId', 'Reviewer ID'],
        ['createdFrom', 'Created from (ISO-8601)'],
        ['createdTo', 'Created to (ISO-8601)'],
      ]
  return (
    <Paper variant="outlined" sx={{ p: 2, mb: 3 }}>
      <Stack
        component="form"
        aria-label={audit ? 'Audit filters' : 'Review filters'}
        spacing={2}
        onSubmit={(event) => {
          void handleSubmit(onApply)(event)
        }}
        noValidate
      >
        <Controller
          name={select}
          control={control}
          render={({ field: { ref, ...props } }) => (
            <TextField
              {...props}
              inputRef={ref}
              value={props.value ?? ''}
              slotProps={{ select: { displayEmpty: true }, inputLabel: { shrink: true } }}
              select
              label={audit ? 'Audit action' : 'Review status'}
              error={!!errors[select]}
              helperText={errors[select]?.message}
            >
              <MenuItem value="">All</MenuItem>
              {choices.map((v) => (
                <MenuItem key={v} value={v}>
                  {v.replaceAll('_', ' ')}
                </MenuItem>
              ))}
            </TextField>
          )}
        />
        <Stack
          direction={{ xs: 'column', md: 'row' }}
          sx={{ flexWrap: 'wrap' }}
          useFlexGap
          spacing={2}
        >
          {fields.map(([name = '', label = '']) => (
            <TextField
              key={name}
              label={label}
              {...field(name)}
              error={!!errors[name]}
              helperText={
                errors[name]?.message ??
                (name.endsWith('From')
                  ? 'Inclusive; e.g. 2026-01-01T00:00:00Z'
                  : name.endsWith('To')
                    ? 'Exclusive upper bound'
                    : 'UUID')
              }
              sx={{ flex: { xs: '0 1 auto', md: '1 1 200px' }, minWidth: 0 }}
            />
          ))}
        </Stack>
        <Stack direction="row" spacing={2}>
          <Button type="submit" variant="contained">
            Apply filters
          </Button>
          <Button
            onClick={() => {
              const empty = Object.fromEntries(Object.keys(initial).map((k) => [k, '']))
              reset(empty)
              onApply(empty)
            }}
          >
            Clear filters
          </Button>
        </Stack>
      </Stack>
    </Paper>
  )
}
