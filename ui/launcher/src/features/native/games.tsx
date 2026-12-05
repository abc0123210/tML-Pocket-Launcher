import { releaseInfo, releaseChannel } from '../../domain/tml-release';
import './terraria-library.css';
import { LabeledSelect, Select } from '../../components/form-controls';
import { useEffect, useRef, useState } from 'react';
import { Badge, Button } from '../../components/ui';
import { useTranslation } from '../../i18n';
import { nativeRequest } from '../../native/bridge';
import type { TerrariaSource } from '../../native/models';
import { useLauncher } from '../../state/launcher';
import { useGameActions } from '../game-actions';
import { NativeReleaseCatalog } from './release-catalog';
import { useNativeActions } from './actions';

const editions = [
  { source: 'steam', label: 'Steam' },
  { source: 'gog', label: 'GOG' },
  { source: 'android', label: 'Terraria PE' },
] as const;

function EditionIcon({ name }: { name: 'login' | 'folder' | 'lock' | 'unlock' }) {
  const mask = `url('./edition-icons/${name}.svg') center / contain no-repeat`;
  return <span aria-hidden="true" className="edition-action-icon" style={{ mask, WebkitMask: mask }} />;
}

export function NativeGamesPage() {
  const { t } = useTranslation();
  const { nativeState, accounts } = useGameActions();
  const launcher = useLauncher();
  const { openDialog, closeDialog, notify } = launcher;
  const { importFile, installedVersions } = useNativeActions(launcher);
  const [library, setLibrary] = useState<'terraria' | 'tml'>('terraria');
  const [gogAccount, setGogAccount] = useState<{ phase: string; owned: boolean } | null>(null);
  const gogOwned = gogAccount?.phase === 'ready' && gogAccount.owned;
  const openingGog = useRef(false);
  const [gogPending, setGogPending] = useState(false);
  const openStoreAccount = async (source: 'steam' | 'gog') => {
    if (source === 'steam' || gogAccount?.phase === 'ready') {
      accounts(source);
      return;
    }
    if (openingGog.current) return;
    openingGog.current = true;
    setGogPending(true);
    try {
      const authorized = await nativeRequest('store.gog.authorize');
      if (authorized !== false) accounts('gog');
    } catch (failure) {
      notify(t(failure instanceof Error ? failure.message : 'GOG 登录失败'));
    } finally {
      openingGog.current = false;
      setGogPending(false);
    }
  };
  useEffect(() => {
    type Status = { phase: string; owned: boolean };
    let initial = true;
    const update = (account: Status) => setGogAccount(account);
    const changed = (event: Event) => { initial = false; update((event as CustomEvent<Status>).detail); };
    window.addEventListener('launcher:gog-account', changed);
    void nativeRequest<{ gog: Status }>('store.status').then(({ gog }) => { if (initial) update(gog); }).catch(() => {});
    return () => { initial = false; window.removeEventListener('launcher:gog-account', changed); };
  }, []);
  const detectedPackage = useRef<string | undefined>(undefined);
  const convertInFlight = useRef(false);
  const [startingConversion, setStartingConversion] = useState(false);
  const convertingPe = nativeState?.operation === 'terraria.mobile.convert' && nativeState.busy;
  const [peStatus, setPeStatus] = useState<'checking' | 'missing' | 'unsupported' | 'ready' | 'error'>('checking');
  useEffect(() => {
    if (library !== 'terraria') return;
    let generation = 0;
    const inspect = async () => {
      if (document.hidden) return;
      const request = ++generation;
      try {
        const result = await nativeRequest<MobileTerrariaResult>('terraria.mobile.inspect');
        if (request !== generation) return;
        const candidates = result.packages.filter(candidate => candidate.status === 'unity');
        const compatible = result.targetTml && (candidates.find(candidate => candidate.packageName === result.packageName) ?? candidates[0]);
        detectedPackage.current = compatible ? compatible.packageName : undefined;
        setPeStatus(compatible ? 'ready' : result.status === 'not-installed' ? 'missing' : 'unsupported');
      } catch {
        if (request === generation) { detectedPackage.current = undefined; setPeStatus('error'); }
      }
    };
    void inspect();
    window.addEventListener('focus', inspect);
    document.addEventListener('visibilitychange', inspect);
    return () => {
      generation++;
      window.removeEventListener('focus', inspect);
      document.removeEventListener('visibilitychange', inspect);
    };
  }, [library]);
  const availableVersions = nativeState?.installedVersions?.filter((version) => version.available) ?? [];
  const selectedVersion = availableVersions.find((version) => version.active);
  const [switchingVersion, setSwitchingVersion] = useState(false);
  const currentTml = selectedVersion?.version
    ?? (nativeState?.installedVersions ? undefined : nativeState?.tml);
  const currentRelease = releaseInfo(currentTml);
  const hasInstalledTml = availableVersions.length > 0 || Boolean(currentTml);
  const versionStatus = !nativeState ? '正在读取已安装版本…'
    : hasInstalledTml ? '尚未选择启动版本' : '尚未安装 tModLoader';
  const installedEditions = nativeState?.installedTerraria ?? [];
  const install = (source: TerrariaSource) => {
    if (source === 'android') {
      openDialog({
        title: 'Terraria PE',
        description: t('本机 Terraria 资源'),
        body: <MobileTerrariaInspection />,
      });
      return;
    }
    openDialog({
      title: t('安装 {source} 版 Terraria', { source: source === 'steam' ? 'Steam' : 'GOG' }),
      description: t(source === 'steam' ? 'Steam ZIP' : 'GOG Linux .sh'),
      actions: (
        <>
          <Button
            onClick={() => {
              closeDialog(false);
              importFile(source === 'steam' ? 'terraria-steam' : 'terraria-gog');
            }}
          >
            {t('导入资源')}
          </Button>
          <Button
            variant="primary"
            onClick={() => {
              closeDialog(false);
              void openStoreAccount(source);
            }}
          >
            {t('登录并下载')}
          </Button>
        </>
      ),
    });
  };
  const convertDetectedPackage = async () => {
    const packageName = detectedPackage.current;
    if (!packageName || peStatus !== 'ready' || nativeState?.busy || convertInFlight.current) return;
    convertInFlight.current = true;
    setStartingConversion(true);
    try {
      await nativeRequest('terraria.mobile.convert', { packageName });
      notify(t('Terraria PE 资源已就绪。'));
    } catch (error) {
      notify(t(error instanceof Error ? error.message : '转换失败'));
    } finally {
      setStartingConversion(false);
      convertInFlight.current = false;
    }
  };
  const changeEdition = (
    method: 'terraria.select' | 'terraria.uninstall',
    source: TerrariaSource,
  ) => void nativeRequest(method, { source }).catch((error: Error) => notify(t(error.message)));

  return (
    <div className="native-games-workspace">
      <div className="native-game-library" data-library={library}>
        <div className="library-picker" role="group" aria-label={t('游戏资源')}>
          <Button
            aria-pressed={library === 'terraria'}
            onClick={() => setLibrary('terraria')}
          >
            Terraria
          </Button>
          <Button aria-pressed={library === 'tml'} onClick={() => setLibrary('tml')}>
            tModLoader
          </Button>
        </div>
        <section
          className="panel native-version-panel"
          aria-labelledby="terraria-library-title"
        >
          <div className="panel-header">
            <h2 id="terraria-library-title">{t('Terraria 游戏管理')}</h2>
          </div>
          <div className="native-versions version-list">
            <div className="terraria-editions">
              {editions.map(({ source, label }) => {
                const installed = installedEditions.find(
                  (edition) => edition.source === source,
                );
                const disabled = !nativeState || nativeState.busy;
                return (
                  <article className="terraria-edition" data-edition={source} data-glass-opt-out="" key={source}>
                    <header className="edition-heading">
                      <h3><img className="edition-brand" src={source === 'android' ? './edition-icons/terraria-mobile-store.jpg' : `./edition-icons/${source}-brand.svg`} alt="" />{label}</h3>
                      <div className="edition-status">
                        <span>{installed?.version || t('未安装')}</span>
                        <Button disabled={disabled} onClick={() => {
                          if (!installed) { install(source); return; }
                          openDialog({ title: label, description: installed.version,
                            body: <div className="native-stack">
                              {installed.active && <Badge>{t('当前使用')}</Badge>}
                              {installed.hasPeTextures && <Badge>{t('带 PE 纹理')}</Badge>}
                              {!installed.active && <Button onClick={() => { closeDialog(false); changeEdition('terraria.select', source); }}>{t('使用此版本')}</Button>}
                              <Button onClick={() => { closeDialog(false); install(source); }}>{t('重新安装')}</Button>
                              <Button onClick={() => openDialog({title: t('卸载 {source} 版 Terraria', {source: label}), description: t('删除此版本的游戏资源。存档和模组会保留。'), actions: <><Button onClick={() => closeDialog()}>{t('取消')}</Button><Button onClick={() => { closeDialog(false); changeEdition('terraria.uninstall', source); }}>{t('卸载')}</Button></>})}>{t('卸载')}</Button>
                            </div> });
                        }}>{t(installed ? '管理' : '安装游戏')}</Button>
                      </div>
                    </header>
                    {source === 'android' ? (
                      <>
                        <Button className="edition-action edition-convert" disabled={disabled || startingConversion || peStatus !== 'ready'} onClick={convertDetectedPackage}>
                          <EditionIcon name={peStatus === 'ready' ? 'unlock' : 'lock'} />{startingConversion || convertingPe ? `${t('正在转换…')}${convertingPe && nativeState.progress >= 0 ? ` ${nativeState.progress}%` : ''}` : t('转换资源')}
                        </Button>
                        <small className="edition-hint" role="status">{t(peStatus === 'ready' ? '已检测到可转换的安装包' : peStatus === 'missing' ? '安装手机版后可转换资源' : peStatus === 'checking' ? '正在检查本机安装包…' : peStatus === 'error' ? '安装包检查失败，请重新检测' : '当前安装包或转换配置不受支持')}</small>
                      </>
                    ) : (
                      <>
                        <Button className="edition-action" disabled={disabled || (source === 'gog' && gogPending)} onClick={() => void openStoreAccount(source)}>
                          <EditionIcon name="login" />{source === 'gog' && gogOwned ? t('下载游戏资源') : `${t('登录')} ${label}`}
                        </Button>
                        <Button className="edition-action" disabled={disabled} onClick={() => importFile(source === 'steam' ? 'terraria-steam' : 'terraria-gog')}>
                          <EditionIcon name="folder" />{t('本地导入')}
                        </Button>
                      </>
                    )}
                  </article>
                );
              })}
            </div>
          </div>
        </section>
        <section
          className="panel native-version-panel"
          aria-labelledby="installed-versions-title"
        >
          <div className="panel-header">
            <h2 id="installed-versions-title">{t('tModLoader 版本')}</h2>
          </div>
          <div className="current-tml-version" aria-live="polite">
            <img src="./tml-official-large.png" alt="" width="72" height="72" />
            <div>
              <strong>{currentTml ? `tModLoader ${currentTml}` : t(versionStatus)}</strong>
              <div className="current-tml-meta">
                {currentTml && <><Badge tone="green">{t('当前版本')}</Badge><Badge>{t(releaseChannel(currentTml))}</Badge></>}
                {currentRelease && <span>{t('发布日期')} <time dateTime={currentRelease.published}>{currentRelease.published}</time></span>}
              </div>
            </div>
            <div className="current-tml-switch">
              {availableVersions.length > 0 && <Select
                label={t('切换 tModLoader 启动版本')}
                value={selectedVersion?.id ?? ''}
                options={[
                  ...(!selectedVersion ? [['', t('选择版本'), true] as const] : []),
                  ...availableVersions.map((version) => [version.id, version.version] as const),
                ]}
                disabled={switchingVersion || nativeState?.busy}
                onChange={async (id) => {
                  if (id === selectedVersion?.id || switchingVersion) return;
                  setSwitchingVersion(true);
                  try {
                    await nativeRequest('versions.select', { id });
                    notify(t('当前启动版本已切换。'));
                  } catch (error) {
                    notify(t(error instanceof Error ? error.message : '操作失败，请刷新后重试。'));
                  } finally {
                    setSwitchingVersion(false);
                  }
                }}
              />}
              {hasInstalledTml ? (
                <Button onClick={installedVersions}>{t('版本管理')}</Button>
              ) : nativeState && (
                <Button disabled={nativeState.busy} onClick={() => importFile('tml')}>{t('导入')}</Button>
              )}
            </div>
          </div>
        </section>
        {library === 'tml' && <NativeReleaseCatalog embedded />}
      </div>
    </div>
  );
}

type MobileTerrariaCandidate = {
  status: 'unity' | 'unsupported';
  packageName: string;
  channel: 'google-play' | 'google-play-jp';
  version: string;
  apkCount: number;
};
type MobileTerrariaResult = {
  status: 'not-installed' | MobileTerrariaCandidate['status'];
  packageName?: string;
  packages: MobileTerrariaCandidate[];
  targetTml: string | null;
};

function MobileTerrariaInspection() {
  const { t, locale } = useTranslation();
  const { nativeState, closeDialog, navigate, notify } = useLauncher();
  const [result, setResult] = useState<MobileTerrariaResult>();
  const [selectedPackage, setSelectedPackage] = useState<string>();
  const [error, setError] = useState('');
  const [conversionError, setConversionError] = useState('');
  const [inspectionAttempt, setInspectionAttempt] = useState(0);
  const [cancelling, setCancelling] = useState(false);
  const converting = nativeState?.busy && nativeState.operation === 'terraria.mobile.convert';
  useEffect(() => {
    let active = true;
    void nativeRequest<MobileTerrariaResult>('terraria.mobile.inspect').then(
      (value) => {
        if (active) setResult(value);
      },
      (failure: Error) => {
        if (active) setError(failure.message);
      },
    );
    return () => {
      active = false;
    };
  }, [inspectionAttempt]);
  if (error) return <p role="alert">{t('安装包检查失败。{error}', { error: t(error) })}</p>;
  if (!result) return <p role="status">{t('正在检查本机安装包…')}</p>;
  if (result.status === 'not-installed') {
    return (
      <div className="native-stack">
        <p role="status">{t('本机未检测到 Google Play 版 Terraria PE。')}</p>
        <div className="dialog-actions">
          <Button
            onClick={() => {
              setResult(undefined);
              setInspectionAttempt((attempt) => attempt + 1);
            }}
          >
            {t('重新检测')}
          </Button>
          <Button
            variant="primary"
            onClick={() =>
              void nativeRequest('terraria.mobile.openStore').catch(() =>
                notify(t('无法打开 Google Play。')),
              )
            }
          >
            {t('前往 Google Play')}
          </Button>
        </div>
      </div>
    );
  }

  const selected = result.packages.find(
    (candidate) => candidate.packageName === (selectedPackage ?? result.packageName),
  );
  if (!selected) return <p role="alert">{t('请重新检测 Terraria PE 安装包。')}</p>;

  const conversionMessage = nativeState?.message ?? '';
  const conversionStep = /^正在转换(贴图、字体和音效|音乐)（(\d+)\/(\d+)）…$/.exec(
    conversionMessage,
  );
  const conversionStatus = conversionStep
    ? t(
        conversionStep[1] === '音乐'
          ? '正在转换音乐（{current}/{total}）…'
          : '正在转换贴图、字体和音效（{current}/{total}）…',
        {
          current: Number(conversionStep[2]).toLocaleString(locale),
          total: Number(conversionStep[3]).toLocaleString(locale),
        },
      )
    : t(conversionMessage);

  return (
    <div className="native-stack">
      {result.packages.length > 1 && (
        <LabeledSelect
          label={t('切换 Terraria 版本')}
          value={selected.packageName}
          options={result.packages.map((candidate) => [
            candidate.packageName,
            t(candidate.channel === 'google-play-jp' ? '日版' : '国际版'),
          ])}
          disabled={converting}
          onChange={(name) => {
            setSelectedPackage(name);
            setConversionError('');
          }}
        />
      )}
      <p>
        {t('已检测到 Terraria {version}，共 {count} 个 APK。', {
          version: selected.version || t('未知版本'),
          count: selected.apkCount.toLocaleString(locale),
        })}
      </p>
      {selected.status === 'unsupported' ? (
        <p>{t('安装包缺少受支持的 Unity 资源容器。')}</p>
      ) : !result.targetTml ? (
        <p>{t('此 APK 未包含 Terraria PE 转换配置。')}</p>
      ) : converting ? (
        <>
          <p role="status">{conversionStatus}</p>
          <progress
            aria-label={t('资源转换进度')}
            max={100}
            value={nativeState.progress >= 0 ? nativeState.progress : undefined}
          />
          <Button
            disabled={cancelling}
            onClick={() => {
              setCancelling(true);
              void nativeRequest('cancel').catch((failure: Error) => {
                setCancelling(false);
                setConversionError(failure.message);
              });
            }}
          >
            {t('取消')}
          </Button>
        </>
      ) : (
        <Button
          variant="primary"
          disabled={!nativeState || nativeState.busy}
          onClick={() => {
            setCancelling(false);
            setConversionError('');
            void nativeRequest('terraria.mobile.convert', {
              packageName: selected.packageName,
            }).then(
              () => {
                closeDialog(false);
                navigate('home');
                notify(t('Terraria PE 资源已就绪。'));
              },
              (failure: Error) => setConversionError(failure.message),
            );
          }}
        >
          {t('转换资源')}
        </Button>
      )}
      {conversionError && <p role="alert">{t(conversionError)}</p>}
    </div>
  );
}
