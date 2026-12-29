const labels: Record<string, string> = {
  ADMIN: 'Administración',
  ASSISTANT: 'Asistencia clínica',
  DOCTOR: 'Especialista',
  NURSE: 'Enfermería',
}

export function roleLabel(role: string) {
  return labels[role] ?? role
}
