import { useCallback, useEffect, useState } from 'react'
import { useSession } from '@/features/auth/application/session-context'
import { appointmentsApi } from '@/features/appointments/data-access/appointments-api'
import { patientsApi } from '@/features/patients/data-access/patients-api'
import { notificationDisplay, type ReminderContext } from './notification-display'

type Notification = { id: string; type: string; title: string; body: string; createdAt: string; readAt?: string | null; patientId?: string | null; reminder?: ReminderContext | null }
type Page = { items: Notification[]; nextCursor?: string | null }

export function NotificationsPage() {
  const { request, state } = useSession()
  const [page, setPage] = useState<Page>({ items: [] })
  const [unread, setUnread] = useState(0)
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState(false)
  const [patientNames, setPatientNames] = useState<Record<string, string>>({})
  const [deliveries, setDeliveries] = useState<Array<{ id: string; status: string; attempts: number }>>([])
  const load = useCallback(async (next?: string | null) => {
    setLoading(true); setError(false)
    try {
      const suffix = next ? `&cursor=${encodeURIComponent(next)}` : ''
      const [history, count] = await Promise.all([request(`/api/v1/notifications?size=20${suffix}`), request('/api/v1/notifications/unread-count')])
      if (!history.ok || !count.ok) throw new Error('notification request failed')
      const data = (await history.json()) as Page; const countData = (await count.json()) as { unreadCount: number }
      setPage(current => next ? { items: [...current.items, ...data.items.filter(item => !current.items.some(existing => existing.id === item.id))], nextCursor: data.nextCursor } : data); setUnread(countData.unreadCount)
      const reminderIds = [...new Set(data.items.flatMap(item => item.reminder?.appointmentId ? [item.reminder.appointmentId] : []))]
      const assignedPatientIds = [...new Set(data.items.flatMap(item => item.type === 'PatientAssigned' && item.patientId ? [item.patientId] : []))]
      const reminderNames = await Promise.all(reminderIds.map(async appointmentId => {
        try {
          const patient = await appointmentsApi(request).patient(appointmentId)
          return [appointmentId, `${patient.firstName} ${patient.lastName}`] as const
        } catch { return [appointmentId, ''] as const }
      }))
      const assignedNames = await Promise.all(assignedPatientIds.map(async patientId => {
        try {
          const patient = await patientsApi(request).detail(patientId)
          return [patientId, `${patient.firstName} ${patient.lastName}`] as const
        } catch { return [patientId, ''] as const }
      }))
      setPatientNames(current => ({
        ...Object.fromEntries(Object.keys(current).filter(key => !assignedPatientIds.includes(key) && !reminderIds.includes(key)).map(key => [key, current[key]])),
        ...Object.fromEntries(reminderNames.filter(([, name]) => name)),
        ...Object.fromEntries(assignedNames.filter(([, name]) => name)),
      }))
    } catch { setError(true) } finally { setLoading(false) }
  }, [request])
  useEffect(() => { const timer = window.setTimeout(() => { void load() }, 0); return () => window.clearTimeout(timer) }, [load])
  useEffect(() => { const timer = window.setInterval(() => void load(), 30_000); return () => window.clearInterval(timer) }, [load])
  async function mark(id?: string) { const response = await request(id ? `/api/v1/notifications/${id}/read` : '/api/v1/notifications/read-all', { method: 'PATCH' }); if (response.ok) void load() }
  if (state.status !== 'authenticated') return null
  const isAdmin = state.roles.includes('ADMIN')
  async function loadDeliveries() { const responses = await Promise.all(['RETRYABLE', 'NOT_DELIVERABLE', 'AMBIGUOUS', 'FAILED'].map(status => request(`/api/v1/notifications/admin/deliveries?status=${status}&limit=20`))); const values = await Promise.all(responses.filter(response => response.ok).map(response => response.json() as Promise<Array<{ id: string; status: string; attempts: number }>>)); setDeliveries(values.flat()) }
  async function retryDelivery(id: string, status: string) { if (status !== 'RETRYABLE') return; const response = await request(`/api/v1/notifications/admin/deliveries/${id}/retry`, { method: 'POST' }); if (response.ok) void loadDeliveries() }
  return <section aria-labelledby="notifications-title">
    <div className="flex items-center justify-between"><div><p className="text-sm text-muted-foreground">Centro personal</p><h1 id="notifications-title" className="text-3xl font-semibold">Notificaciones {unread > 0 && <span className="text-base">({unread} sin leer)</span>}</h1></div><button className="rounded-md border px-3 py-2 text-sm" onClick={() => void mark()}>Marcar todas como leídas</button></div>
    {loading && <p role="status" className="mt-6">Cargando…</p>}{error && <p role="alert" className="mt-6">No se pudieron cargar las notificaciones.</p>}
    {!loading && !error && page.items.length === 0 && <p className="mt-6 text-muted-foreground">No tienes notificaciones.</p>}
    <div className="mt-6 grid gap-3">{page.items.map(item => { const nameKey = item.type === 'PatientAssigned' ? item.patientId : item.reminder?.appointmentId; const display = notificationDisplay(item, nameKey ? patientNames[nameKey] : undefined); return <article key={item.id} className={`rounded-xl border p-4 ${item.readAt ? '' : 'bg-clinical-tint'}`}><div className="flex justify-between gap-4"><h2 className="font-medium">{display.title}</h2>{!item.readAt && <button className="text-sm underline" onClick={() => void mark(item.id)}>Marcar leída</button>}</div><p className="mt-1 text-sm">{display.body}</p><time className="mt-2 block text-xs text-muted-foreground">{new Date(item.createdAt).toLocaleString()}</time></article> })}</div>
    {page.nextCursor && <button className="mt-6 rounded-md border px-3 py-2" onClick={() => void load(page.nextCursor)}>Cargar más</button>}
    {isAdmin && <section className="mt-10" aria-labelledby="delivery-title"><h2 id="delivery-title" className="text-xl font-semibold">Supervisión de entregas</h2><button className="mt-3 rounded-md border px-3 py-2 text-sm" onClick={() => void loadDeliveries()}>Actualizar</button>{deliveries.map(item => <div key={item.id} className="mt-3 flex items-center justify-between rounded border p-3 text-sm"><span>{item.status} · {item.attempts} intentos</span>{item.status === 'RETRYABLE' ? <button className="underline" onClick={() => void retryDelivery(item.id, item.status)}>Reintentar</button> : <span className="text-muted-foreground">Revisión manual</span>}</div>)}</section>}
  </section>
}
