import type { TFunction } from "i18next"
import type { BadgeProps } from "@/components/ui/badge"

export const TENANT_ROLE_ORDER = ["TENANT_ADMIN", "WORK_OWNER", "MEMBER", "OBSERVER"] as const
export type TenantRoleCode = (typeof TENANT_ROLE_ORDER)[number]

export interface RoleDisplayMeta {
  code: string
  label: string
  description: string
  variant: NonNullable<BadgeProps["variant"]>
}

const TENANT_ROLE_VARIANT: Record<string, NonNullable<BadgeProps["variant"]>> = {
  TENANT_ADMIN: "blue",
  WORK_OWNER: "emerald",
  MEMBER: "outline",
  OBSERVER: "default",
}

const PROJECT_ROLE_VARIANT: Record<string, NonNullable<BadgeProps["variant"]>> = {
  OWNER: "blue",
  ADMIN: "blue",
  PROJECT_LEAD: "emerald",
  REVIEWER: "amber",
  MEMBER: "outline",
  VIEWER: "default",
}

export function getTenantRoleMeta(role: string, t: TFunction): RoleDisplayMeta {
  const code = (role || "").toUpperCase()
  return {
    code,
    label: t(`center.hubConsole.roles.tenant.${code}.label`, { defaultValue: code }),
    description: t(`center.hubConsole.roles.tenant.${code}.desc`, { defaultValue: "" }),
    variant: TENANT_ROLE_VARIANT[code] ?? "outline",
  }
}

export function getProjectRoleMeta(role: string, t: TFunction): RoleDisplayMeta {
  const code = (role || "").toUpperCase()
  return {
    code,
    label: t(`center.hubConsole.roles.project.${code}.label`, { defaultValue: code }),
    description: t(`center.hubConsole.roles.project.${code}.desc`, { defaultValue: "" }),
    variant: PROJECT_ROLE_VARIANT[code] ?? "outline",
  }
}
