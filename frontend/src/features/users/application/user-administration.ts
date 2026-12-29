import { useQuery, useQueryClient } from '@tanstack/react-query'
import { useSession } from '../../auth/application/session-context'
import { usersApi, type User } from '../data-access/users-api'

export function userAdministrationAccess(roles: readonly string[], permissions: readonly string[]) {
  const admin = roles.includes('ADMIN')
  const has = (permission: string) => permissions.includes(permission)
  return {
    create: admin && has('USER_CREATE') && has('ROLE_ASSIGN'),
    update: admin && has('USER_UPDATE'),
    status: admin && has('USER_STATUS_UPDATE'),
    assignRoles: admin && has('ROLE_ASSIGN'),
    readRoles: has('ROLE_READ'),
    readPermissions: has('PERMISSION_READ'),
  }
}

export const userKeys = {
  lists: ['identity', 'users', 'list'] as const,
  detail: (id: string) => ['identity', 'users', 'detail', id] as const,
  roles: ['identity', 'roles'] as const,
  permissions: ['identity', 'permissions'] as const,
}

export function useUserAdministration() {
  const { state, request, endChangedSession, updateOwnProfile, getSnapshot } = useSession()
  const queryClient = useQueryClient()
  const access =
    state.status === 'authenticated' && !state.ending
      ? userAdministrationAccess(state.roles, state.permissions)
      : userAdministrationAccess([], [])
  const roles = useQuery({
    queryKey: userKeys.roles,
    enabled: access.readRoles,
    queryFn: ({ signal }) => usersApi.roles(request, signal),
  })

  function recordChange(user: User, endsSession = false) {
    const current = getSnapshot()
    if (
      current.status !== 'authenticated' ||
      state.status !== 'authenticated' ||
      current.ending ||
      current.profile.id !== state.profile.id
    )
      return
    if (endsSession && user.id === current.profile.id) {
      endChangedSession()
      return
    }
    if (user.id === current.profile.id) updateOwnProfile(user)
    queryClient.setQueryData(userKeys.detail(user.id), user)
    void queryClient.invalidateQueries({ queryKey: userKeys.lists })
  }

  return {
    access,
    roles,
    request,
    recordChange,
    viewerId: state.status === 'authenticated' ? state.profile.id : undefined,
  }
}
