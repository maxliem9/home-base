// Zentrale Einstellungen (#99). A dedicated hub reached via the gear in the
// account corner (not a primary nav tab), split into subpages by domain. Only
// rarely-changed configuration lives here; workflow objects (todo lists, the
// time tracker itself) stay in their own views. Subpages: Haushalt · Konto ·
// Benachrichtigungen (#100) · Zeiterfassung · Abwesenheit (#99). Built to grow.
import { useTranslation } from 'react-i18next'
import type { TFunction } from 'i18next'
import type { Theme } from '../../ui/theme'
import { Icon } from '../../ui/Icon'
import { Button, PageHead } from '../../ui/primitives'
import { HouseholdSettings } from './HouseholdSettings'
import { KontoSettings } from './KontoSettings'
import { NotificationsSettings } from './NotificationsSettings'
import { TimeSettings } from './TimeSettings'
import { TodosSettings } from './TodosSettings'
import { ShoppingCategoriesSettings } from './ShoppingCategoriesSettings'
import { AbwesenheitSettings } from './AbwesenheitSettings'
import { AboutSettings } from './AboutSettings'

export type SettingsTab = 'household' | 'account' | 'notifications' | 'todos' | 'shopping' | 'time' | 'absence' | 'about'

// Built with the reactive `t` inside the hub so the tab labels follow a language switch.
const buildSubnav = (t: TFunction): { id: SettingsTab; label: string; icon: string }[] => [
  { id: 'household', label: t('settings.household'), icon: 'home' },
  { id: 'account', label: t('settings.account'), icon: 'lock' },
  { id: 'notifications', label: t('settings.notifications'), icon: 'send' },
  { id: 'todos', label: t('settings.todos'), icon: 'check' },
  { id: 'shopping', label: t('settings.shopping'), icon: 'cart' },
  { id: 'time', label: t('settings.time'), icon: 'clock' },
  { id: 'absence', label: t('settings.absence'), icon: 'calendar' },
  // Zuletzt: rein informativ (Build-Version, #626), kein Einstellungs-Ziel.
  { id: 'about', label: t('settings.about'), icon: 'info' },
]

export function SettingsView({
  token, active, onChangeTab, onClose, onLogout, onTokenChange, onHouseholdRenamed,
  theme, themeLoaded, onChangeTheme,
}: {
  token: string
  active: SettingsTab
  onChangeTab: (tab: SettingsTab) => void
  onClose: () => void
  onLogout: (opts?: { force?: boolean }) => void
  onTokenChange: (token: string) => void
  onHouseholdRenamed: (name: string) => void
  theme: Theme
  themeLoaded: boolean
  onChangeTheme: (next: Theme) => Promise<boolean>
}) {
  const { t } = useTranslation()
  const SUBNAV = buildSubnav(t)
  const current = SUBNAV.find((s) => s.id === active) ?? SUBNAV[0]
  return (
    <div className="hb-page">
      <PageHead
        eyebrow={t('settings.title')}
        title={current.label}
        actions={<Button variant="ghost" size="sm" icon="x" onClick={onClose}>{t('common.close')}</Button>}
      />
      <div className="hb-settings-grid">
        <nav className="hb-settings-nav" aria-label={t('settings.title')}>
          {SUBNAV.map((s) => (
            <button
              key={s.id}
              className={`hb-navitem${active === s.id ? ' is-active' : ''}`}
              onClick={() => onChangeTab(s.id)}
            >
              <Icon name={s.icon} size={20} stroke={2} />
              <span>{s.label}</span>
            </button>
          ))}
        </nav>
        <div className="hb-settings-body">
          {active === 'household' && <HouseholdSettings token={token} onLogout={onLogout} onRenamed={onHouseholdRenamed} />}
          {active === 'account' && (
            <KontoSettings
              token={token}
              onLogout={onLogout}
              onTokenChange={onTokenChange}
              theme={theme}
              themeLoaded={themeLoaded}
              onChangeTheme={onChangeTheme}
            />
          )}
          {active === 'notifications' && <NotificationsSettings token={token} onLogout={onLogout} />}
          {active === 'todos' && <TodosSettings token={token} onLogout={onLogout} />}
          {active === 'shopping' && <ShoppingCategoriesSettings token={token} onLogout={onLogout} />}
          {active === 'time' && <TimeSettings token={token} onLogout={onLogout} />}
          {active === 'absence' && <AbwesenheitSettings token={token} onLogout={onLogout} />}
          {active === 'about' && <AboutSettings token={token} onLogout={onLogout} />}
        </div>
      </div>
    </div>
  )
}
