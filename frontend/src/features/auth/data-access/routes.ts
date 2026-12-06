export const authRoutes = [
  { path: /^\/api\/v1\/auth\/me$/, methods: ['GET'], cookies: true },
  {
    path: /^\/api\/v1\/auth\/(login|refresh|logout|logout-all)$/,
    methods: ['POST'],
    cookies: true,
    csrf: true,
  },
  { path: /^\/api\/v1\/users\/me\/password$/, methods: ['PUT'], cookies: true },
]
