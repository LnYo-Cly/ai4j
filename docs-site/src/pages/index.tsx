import type {ReactNode} from 'react';
import clsx from 'clsx';
import Link from '@docusaurus/Link';
import useDocusaurusContext from '@docusaurus/useDocusaurusContext';
import Layout from '@theme/Layout';
import HomepageFeatures from '@site/src/components/HomepageFeatures';
import Heading from '@theme/Heading';

import styles from './index.module.css';

const quickRoutes = [
  {
    title: '开始调用模型',
    description: '从 Maven 依赖、配置和第一段 Java 调用开始。',
    to: '/docs/getting-started/quickstart-java',
  },
  {
    title: 'Desktop 工作台与 GUI 积木插槽',
    description: '三栏 AppFrame、Right DockKit、统一设置中心与 5 原语动态插件插槽。',
    to: '/docs/products/coding-agent/desktop-gui-and-slots',
  },
  {
    title: '五大预设与默认工具体系',
    description: 'Standard / Harness CEO / PTC / Minimal / Creator、Plan 覆盖层与原生优先联网。',
    to: '/docs/products/coding-agent/presets-plan-and-tools',
  },
  {
    title: 'Harness 2.0 治理与 Fleet',
    description: 'CQRS 账本、三类多智能体、SDK/ACP/A2A 可插拔 Runtime 与多节点协同。',
    to: '/docs/agent/harness-governance-and-fleet',
  },
  {
    title: '接入 Agent 与 Skills',
    description: '了解运行时、按需渐进披露 Skill、权限、压缩与轨迹观测边界。',
    to: '/docs/agent/overview',
  },
  {
    title: '连接 MCP 与查 Javadoc',
    description: '接入 Streamable HTTP MCP 网关，或按模块查阅官方 Java API 文档。',
    to: '/docs/capabilities/mcp/streamable-http',
  },
];

function HomepageHeader() {
  const {siteConfig} = useDocusaurusContext();
  return (
    <header className={clsx('hero hero--primary', styles.heroBanner)}>
      <div className="container">
        <Heading as="h1" className="hero__title">
          {siteConfig.title}
        </Heading>
        <p className="hero__subtitle">{siteConfig.tagline}</p>
        <div className={styles.buttons}>
          <Link className="button button--secondary button--lg" to="/docs/intro">
            开始阅读文档
          </Link>
          <Link className="button button--info button--lg margin-left--md" to="/docs/products/coding-agent/overview">
            查看 Coding Agent
          </Link>
        </div>
      </div>
    </header>
  );
}

function QuickNavigation() {
  return (
    <section className={styles.quickRoutes} aria-labelledby="quick-routes-heading">
      <div className="container">
        <Heading as="h2" id="quick-routes-heading">按任务进入</Heading>
        <p className={styles.quickRoutesIntro}>
          从一个明确入口开始；导航栏搜索可用于直接定位类型、配置项和示例。
        </p>
        <div className={styles.quickRouteGrid}>
          {quickRoutes.map((route) => (
            <Link className={styles.quickRoute} key={route.to} to={route.to}>
              <Heading as="h3">{route.title}</Heading>
              <p>{route.description}</p>
            </Link>
          ))}
        </div>
      </div>
    </section>
  );
}

export default function Home(): ReactNode {
  const {siteConfig} = useDocusaurusContext();
  return (
    <Layout
      title={`${siteConfig.title}`}
      description="AI4J 官方文档：JDK8 友好的 Java 大模型 SDK、Coding Agent、MCP 与 Agent 架构。">
      <HomepageHeader />
      <main>
        <QuickNavigation />
        <HomepageFeatures />
      </main>
    </Layout>
  );
}

