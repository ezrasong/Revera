"""Merge public Revera heads in an isolated Actions checkout of OriginOS."""
import os
from pathlib import Path
import re
import subprocess

TARGET = "feature/originos-edition"
SOURCES = {
    "github": "https://github.com/caruno-git/Revera.git",
    "forgejo": "https://revera.caruno.wtf/carunodev/Revera.git",
}

# These files implement the personal player, update path and Android integration.
# Preserve their exact contents even when Git would merge an edit cleanly.
PROTECTED = {
    "AccountAudio.kt", "AdProgress.kt", "Media.kt", "PageRecoveryRules.kt",
    "PlaybackLatency.kt", "PlaybackRecovery.kt", "PlaybackTiming.kt", "ResumePoint.kt",
    "SpotifyPlayer.kt", "TrackChanges.kt", "WebLookahead.kt", "Bridge.kt",
    "SpotifyListenSync.kt", "SpotifyListenSyncConnect.kt", "player-bridge.js",
    "YtmPage.kt", "YtmWebPlayback.kt", "AppUpdater.kt", "PersonalUpdateFeed.kt",
    "UpdateChecker.kt", "AppUpdatePrompt.kt", "AutoplayHistory.kt", "AutoplayPlan.kt",
    "NativeAudio.kt", "NativePlaybackRecovery.kt", "SkipBurst.kt", "SongPlayer.kt",
    "PlaybackDiagnostics.kt", "Media3DrmPlayer.kt", "CdnItem.kt", "StartupWindow.kt",
    "NativeEngine.kt", "MyspotiRuntime.kt", "NowPlayingInfo.kt", "PlaybackCoverLoader.kt",
    "PlaybackLockController.kt", "PlaybackService.kt", "PlaybackSessionPresenter.kt",
    "WebPlayerHost.kt", "WebPlayerRecovery.kt", "PlaybackMediaSessionTest.kt",
    "ControlLatencyTest.kt", "AdFlagTest.kt", "EngineStateTest.kt", "PageRecoveryRulesTest.kt",
    "PickDuringAdTest.kt", "SpotifyPlayerCharacterizationTest.kt", "TrackChangesTest.kt",
    "SpotifyListenSyncTest.kt", "connect-device-state.js", "ytm-adblock-harness.js",
    "UpdateCheckerTest.kt", "AutoplayHistoryTest.kt", "NativePlaybackRecoveryTest.kt",
    "SkipBurstTest.kt", "SegmentDataSourceTest.kt", "SessionTest.kt",
    "spotify_full_logo.xml", "widget_now_playing.xml", "AccountProviderSignIn.kt",
    "SettingsPlayerUiPrefs.kt", "ImmersiveSettingsSystem.kt", "SettingsSourcesAndAccountTabs.kt",
    "NowPlayingWidget.kt", "SettingsSearch.kt", "ImmersivePage.kt", "SupporterSheet.kt",
    "SetupScreen.kt", "PlaybackModels.kt",
}


def protected(path):
    if path.startswith((".github/", "base/app/src/spotify/")):
        return True
    if path in {"tools/build_originos.ps1", "tools/serve_personal_updates.py", "docs/originos.md",
                "base/app/build.gradle.kts", "base/config/slop-guard-baseline.properties"}:
        return True
    return path.startswith("base/") and Path(path).name in PROTECTED


def git(*args):
    return subprocess.check_output(["git", *args], text=True).strip()


def merge(name, tip):
    if git("merge-base", "HEAD", tip) == tip:
        return
    result = subprocess.run(["git", "merge", "--no-commit", "--no-ff", tip])
    if result.returncode not in (0, 1) or git("rev-parse", "--verify", "MERGE_HEAD") != tip:
        raise SystemExit(f"Could not merge {name}")
    paths = git("diff", "--cached", "--no-renames", "--name-only", "-z", "HEAD").split("\0")
    keep = [path for path in paths if protected(path)]
    if keep:
        print("Keeping OriginOS versions", *keep, sep="\n")
        git("--literal-pathspecs", "restore", "--source=HEAD", "--staged", "--worktree", "--", *keep)
    conflicts = git("diff", "--name-only", "--diff-filter=U")
    if conflicts:
        raise SystemExit(f"Resolve {name} conflicts manually\n{conflicts}")
    git("commit", "-m", f"Merge Revera {name} through {tip[:10]} into OriginOS")


def next_build(tags):
    builds = [int(m[1]) for tag in tags if (m := re.fullmatch(r"originos-1\.1\.0-([1-9][0-9]*)", tag))]
    if not builds or max(builds) < 15:
        raise SystemExit("Missing OriginOS release history")
    return max(builds) + 1


def main():
    if git("status", "--porcelain"):
        raise SystemExit("Sync requires a clean, disposable checkout")
    for role in ("AUTHOR", "COMMITTER"):
        os.environ[f"GIT_{role}_NAME"] = "github-actions[bot]"
        os.environ[f"GIT_{role}_EMAIL"] = "41898282+github-actions[bot]@users.noreply.github.com"
    git("fetch", "--no-tags", "origin", f"refs/heads/{TARGET}")
    start = git("rev-parse", "FETCH_HEAD")
    git("switch", "--detach", start)
    heads = []
    for name, url in SOURCES.items():
        git("fetch", "--no-tags", url, "refs/heads/main")
        tip = git("rev-parse", "FETCH_HEAD")
        heads.append(tip)
        merge(name, tip)

    # The publisher independently recreates the tested tree on a fresh runner.
    tree = git("write-tree")
    changed = git("rev-parse", "HEAD") != start
    if not changed and os.getenv("STAGE_CURRENT") != "true" and "EXPECTED_REVISION" not in os.environ:
        print("OriginOS already contains both Revera heads")
        return
    build = next_build(git("tag", "--list", "originos-*").splitlines())
    revision = "-".join([start, *heads, tree, str(build)])
    if "EXPECTED_REVISION" in os.environ:
        if revision != os.environ["EXPECTED_REVISION"]:
            raise SystemExit("Branch, upstream, release number or merge result changed during testing")
        if changed:
            git("push", "origin", f"HEAD:refs/heads/{TARGET}")
    else:
        with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf8") as output:
            print(f"revision={revision}\ntree={tree}\nbuild={build}", file=output)


if __name__ == "__main__":
    main()
