# MekaFlow

Interactive recipe flowchart, FE/time/upgrade calculator, and ME stock deficit planner for Minecraft **1.20.1 (Forge)** and **1.21.1 (NeoForge)**.

MekaFlow indexes recipes from **JEI** or **EMI** and visualizes multi-step, high-parallel, and cyclic production chains as an interactive flowchart—built with Mekanism, Applied Energistics 2, and large tech modpacks in mind, while working with arbitrary modded recipes.

---

## Features

- **Automatic Recipe Indexing (JEI / EMI)**
  - Extracts item, fluid, and Mekanism chemical recipes across installed mods.
  - Supports **Upstream** (how to craft), **Downstream** (uses), and **Bidirectional** charts.
  - Supports **Merged (DAG)** and **Expanded Tree** graph modes, plus **Left-to-Right** and **Top-to-Bottom** layouts.
- **Exact Math & Production Planning**
  - Uses exact rational arithmetic (`BigRational`) to avoid rounding errors on large or fractional batches.
  - Switch between **Batch**, **Per Sec**, and **Per Min** throughput modes.
  - Handles byproducts, catalysts, and cyclic/feedback loops with configurable recipe selection patterns (**Standard** / **Shortcut**) and per-node recipe overrides.
- **Tech Mod Integrations (All Optional)**
  - **Mekanism**: Machine tiers (Basic–Ultimate), Speed/Energy/Gas/Stack upgrade presets & per-node tuning, FE/t and processing time calculation.
  - **Applied Energistics 2 (AE2) / Applied Mekanistics**: Deducts ME network and player inventory stock from requirements (server live sync when installed on the server, or client terminal cache / inventory-only fallback).
  - **Ars Nouveau**: Accounts for Source requirements in recipes (1.21.1).
- **Summary & Export**
  - Summary modal (`B`) for raw materials, ME stock diff, required machines, total/peak FE, critical path, byproducts, and catalysts.
  - Export charts to **JSON** (save/load), **SVG**, and tiled high-resolution **PNG**.

---

## Requirements

| Edition | Minecraft | Mod Loader | Java |
| --- | --- | --- | --- |
| Forge | 1.20.1 | Forge 47.4.0+ | Java 17 |
| NeoForge | 1.21.1 | NeoForge 21.1+ | Java 21 |

- **Recommended (Client)**: **JEI** or **EMI** (required to index recipes).
- **Optional Integrations**: Mekanism, Applied Energistics 2, Applied Mekanistics, Astral Mekanism & Energistics.

---

## Quick Start / Controls

- Hover over any item/fluid/chemical in JEI, EMI, or an inventory:
  - **`T`**: Open Upstream FlowChart (what is needed to make it)
  - **`Y`**: Open Downstream FlowChart (what it is used for)
  - You can also click the **FlowChart** button on the JEI recipe screen.
- Inside the FlowChart screen:
  - **Drag / Scroll**: Pan and zoom
  - **Left-click node**: Select node and inspect/override recipe, machine tier, upgrades, or manual ticks/FE
  - **Right-click node**: Toggle Pin Raw (stop expanding upstream)
  - **`R` / `U` / `M`**: Open recipe / uses / machine recipe in JEI or EMI
  - **`B`**: Open Materials / ME Stock / Machines / Power & Time summary
  - **`Ctrl+F`**: Search nodes in the current chart
  - **`Backspace`**: Return to the previous chart

---

## Building from Source

Run from the repository root:

```bash
# Pure-Java core unit tests (Java 17)
./gradlew -p core test

# Minecraft 1.20.1 Forge JAR (Java 17)
./gradlew -p mc1201-forge build

# Minecraft 1.21.1 NeoForge JAR (Java 21)
./gradlew -p mc1211-neoforge build
```

Built JARs are placed in:
- `mc1201-forge/build/libs/mekaflow-forge-<version>.jar`
- `mc1211-neoforge/build/libs/mekaflow-neoforge-<version>.jar`

---

## 日本語概要

Minecraft **1.20.1 (Forge)** / **1.21.1 (NeoForge)** 両対応のレシピ加工フローチャート＆収支計算 MOD です。

JEI / EMI から環境内の全 MOD レシピを自動収集し、多段・並列・循環を含む加工チェーンをフローチャートとして可視化・計算します。

- **主な機能**: 元加工 / 派生 / 双方向チャート、バッチ / 毎秒 / 毎分の生産計算、Mekanism ティア・アップグレード別電力/時間計算、AE2 ME 倉庫・手持ち在庫差分、代替レシピ切替（標準 / 短縮優先 / 個別固定）、必要素材・機械・電力サマリー、JSON / SVG / 高解像度 PNG 出力
- **基本操作**: JEI / EMI やインベントリ上でアイテムにカーソルを合わせて **`T`**（元加工チャート）または **`Y`**（派生チャート）を押します。チャート画面では **`B`** で必要素材一覧、**`Ctrl+F`** でノード検索、ノード右クリックで原料固定ができます。

---

## License

All Rights Reserved. See [LICENSE](LICENSE) for details.
