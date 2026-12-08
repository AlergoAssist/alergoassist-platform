import { createRoot } from 'react-dom/client'
import './app/styles.css'

const root = document.getElementById('root')
if (!root) throw new Error('Application root is missing')

createRoot(root).render(
  <main className="mx-auto max-w-xl p-8">
    <h1 className="text-3xl font-semibold">AlergoAssist QA</h1>
    <p className="mt-4 text-muted-foreground">
      Vista provisional. El inicio de sesión estará disponible cuando se habilite el acceso seguro
      al entorno QA.
    </p>
  </main>,
)
