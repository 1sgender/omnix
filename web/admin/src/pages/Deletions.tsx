import { useState } from 'react'
import { useInfiniteQuery, useMutation, useQueryClient } from '@tanstack/react-query'
import { endpoints } from '../api/endpoints'
import { isApiError } from '../api/client'
import type { DeletionRequestRow } from '../api/types'
import {
  Badge, Button, DataTable, EmptyState, ErrorState, LoadMore, Modal, SkeletonRows, ToastList, formatDateTime
} from '../components/ui'
import { useToasts } from '../hooks/useToasts'
import { useAuth } from '../state/auth'

const STATUSES = {
  PENDING: { label: 'Ждёт решения', tone: 'info' },
  APPROVED: { label: 'Разрешено, телефон удалит', tone: 'warn' },
  DONE: { label: 'Удалено', tone: 'ok' },
  REJECTED: { label: 'Отклонено', tone: 'muted' },
  CANCELED: { label: 'Отозвано человеком', tone: 'muted' }
} as const

const FILTERS = [
  { value: 'PENDING', label: 'Ждут решения' },
  { value: 'APPROVED', label: 'Разрешены' },
  { value: 'DONE', label: 'Удалены' },
  { value: 'REJECTED', label: 'Отклонены' },
  { value: '', label: 'Все' }
]

const KINDS: Record<DeletionRequestRow['kind'], string> = {
  MEMORY: 'Вся память OMNIX',
  CHAT_HISTORY: 'История запросов и чаты'
}

export default function Deletions() {
  const { can } = useAuth()
  const { toasts, ok, err } = useToasts()
  const queryClient = useQueryClient()
  const [status, setStatus] = useState('PENDING')
  const [dialog, setDialog] = useState<{ row: DeletionRequestRow; approve: boolean } | null>(null)
  const canDecide = can('DELETIONS_APPROVE')

  const list = useInfiniteQuery({
    queryKey: ['deletions', status],
    queryFn: ({ pageParam }) => endpoints.deletions({ status, page: pageParam }),
    initialPageParam: 0,
    getNextPageParam: (last, all) => (last.requests.length === 50 ? all.length : undefined)
  })

  const decide = useMutation({
    mutationFn: (a: { id: string; approve: boolean }) => endpoints.resolveDeletion(a.id, a.approve),
    onSuccess: (_, a) => {
      ok(a.approve ? 'Разрешено: телефон удалит данные, когда выйдет на связь' : 'Отклонено: на телефоне ничего не удалится')
      void queryClient.invalidateQueries({ queryKey: ['deletions'] })
      setDialog(null)
    },
    onError: (e) => {
      err(isApiError(e) ? e.message : 'Действие не удалось')
      void queryClient.invalidateQueries({ queryKey: ['deletions'] })
      setDialog(null)
    }
  })

  const rows = list.data?.pages.flatMap((p) => p.requests) ?? []

  return (
    <div>
      <div className="toolbar">
        <div className="tabs" role="tablist" aria-label="Статус запроса">
          {FILTERS.map((f) => (
            <button key={f.value} role="tab" aria-selected={status === f.value}
              className={`tab ${status === f.value ? 'active' : ''}`} onClick={() => setStatus(f.value)}>
              {f.label}
            </button>
          ))}
        </div>
      </div>

      {list.isLoading ? <SkeletonRows rows={6} cols={4} /> : null}
      {list.isError ? <ErrorState error={list.error} retry={() => void list.refetch()} /> : null}
      {!list.isLoading && !list.isError ? (
        rows.length === 0 ? (
          <div className="table-wrap">
            <EmptyState title="Запросов нет" desc="Запрос появится, когда пользователь нажмёт «Удалить» в разделе «Приватность» приложения" />
          </div>
        ) : (
          <>
            <DataTable headers={['Что удалить', 'Статус', 'Попросили', 'Решение']}>
              {rows.map((row) => (
                <tr key={row.id}>
                  <td>
                    {KINDS[row.kind]}
                    <div className="mono dim" title={row.accountId}>{row.accountRef ?? row.accountId.slice(0, 8)}</div>
                  </td>
                  <td>
                    {canDecide && row.status === 'PENDING' ? (
                      <div style={{ display: 'flex', flexWrap: 'wrap', gap: 8 }}>
                        <Button size="sm" variant="danger" onClick={() => setDialog({ row, approve: true })}>Разрешить</Button>
                        <Button size="sm" onClick={() => setDialog({ row, approve: false })}>Отклонить</Button>
                      </div>
                    ) : (
                      <Badge tone={STATUSES[row.status].tone}>{STATUSES[row.status].label}</Badge>
                    )}
                  </td>
                  <td className="dim">{formatDateTime(row.createdAt)}</td>
                  <td className="dim">{row.resolvedAt ? `${formatDateTime(row.resolvedAt)} · ${row.resolvedBy ?? ''}` : '—'}</td>
                </tr>
              ))}
            </DataTable>
            <LoadMore onClick={() => void list.fetchNextPage()} loading={list.isFetchingNextPage} disabled={!list.hasNextPage} />
          </>
        )
      ) : null}

      {dialog ? (
        <Modal title={dialog.approve ? 'Разрешить удаление?' : 'Отклонить запрос?'}
          sub={`${KINDS[dialog.row.kind]}, аккаунт ${dialog.row.accountRef ?? dialog.row.accountId.slice(0, 8)}`}
          onClose={() => setDialog(null)}>
          <p style={{ fontSize: 13.5, lineHeight: 1.6 }}>
            {dialog.approve
              ? 'Телефон пользователя удалит эти данные, когда приложение выйдет на связь. Вернуть их будет нельзя.'
              : 'На телефоне ничего не удалится. Пользователь увидит, что запрос отклонён.'}
          </p>
          <div className="modal-actions">
            <Button onClick={() => setDialog(null)}>Назад</Button>
            <Button variant={dialog.approve ? 'danger' : 'primary'} loading={decide.isPending}
              onClick={() => decide.mutate({ id: dialog.row.id, approve: dialog.approve })}>
              {dialog.approve ? 'Разрешить удаление' : 'Отклонить'}
            </Button>
          </div>
        </Modal>
      ) : null}
      <ToastList items={toasts} />
    </div>
  )
}
