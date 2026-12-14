"""
StrictRecords — Dashboard Marketplace & Coins UI Augmentation.
Injects the Coins Economy & Marketplace page, sidebar link, Admin price/threshold editor,
and live client JS into DASHBOARD_HTML.
"""

from __future__ import annotations


MARKETPLACE_NAV_BUTTON = """
      <button class="nav-item" id="nav-item-marketplace" title="Coins Marketplace" onclick="navAppPage('marketplace')">
        <span class="nav-item-icon">
          <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
            <circle cx="12" cy="12" r="9"/><path d="M9 12h6"/><path d="M12 9v6"/>
          </svg>
        </span>
        <span>Marketplace</span>
        <span class="nav-badge" id="marketplaceCoinNavBadge" style="background:rgba(245,158,11,0.16); color:#f59e0b;">0 🪙</span>
      </button>
"""

MARKETPLACE_ROUTE_BUTTON = """
          <button type="button" class="secondary-route-item" data-route-id="marketplace" onclick="navAppPage('marketplace')"><span>Marketplace</span></button>
"""


MARKETPLACE_PAGE_HTML = """
      <!-- ── COINS ECONOMY & MARKETPLACE SECTION ── -->
      <section class="app-page" id="page-marketplace">
        <div style="display:flex; justify-content:space-between; align-items:flex-start; margin-bottom:20px; flex-wrap:wrap; gap:12px;">
          <div>
            <div style="display:flex; align-items:center; gap:8px; margin-bottom:4px;">
              <h2 style="font-size:1.45rem; font-weight:800; color:var(--text);">🪙 Coins &amp; Marketplace</h2>
              <span class="badge" style="background:rgba(245,158,11,0.15); color:#f59e0b; border:1px solid #f59e0b; font-size:0.70rem;">FIRST-USE ACTIVATION</span>
            </div>
            <div style="font-size:0.80rem; color:var(--text-secondary);">
              Every <span id="mktThresholdLabel">150</span> eligible points supports 1 Coin. Spending Coins never deducts points. Timers start on first actual foreground use.
            </div>
          </div>
          <div style="display:flex; gap:8px;">
            <button type="button" class="btn btn-primary btn-sm" onclick="refreshMarketplaceUI(true)">🔄 Refresh</button>
          </div>
        </div>

        <!-- Wallet Banner -->
        <div class="card" style="padding:18px; margin-bottom:16px; border-left:4px solid #f59e0b;">
          <div style="display:grid; grid-template-columns:repeat(auto-fit, minmax(170px, 1fr)); gap:12px;">
            <div style="background:var(--surface-alt); padding:12px; border-radius:10px;">
              <div style="font-size:0.72rem; color:var(--text-secondary); font-weight:700;">AVAILABLE COINS</div>
              <div id="mktAvailableCoins" style="font-size:1.65rem; font-weight:900; color:#f59e0b; margin-top:4px;">0</div>
            </div>
            <div style="background:var(--surface-alt); padding:12px; border-radius:10px;">
              <div style="font-size:0.72rem; color:var(--text-secondary); font-weight:700;">ELIGIBLE POINTS BALANCE</div>
              <div id="mktEligiblePoints" style="font-size:1.45rem; font-weight:800; color:#06b6d4; margin-top:4px;">0</div>
              <div id="mktPointsToNext" style="font-size:0.72rem; color:var(--text-muted); margin-top:2px;">150 pts to next Coin</div>
            </div>
            <div style="background:var(--surface-alt); padding:12px; border-radius:10px;">
              <div style="font-size:0.72rem; color:var(--text-secondary); font-weight:700;">COIN ENTITLEMENT</div>
              <div id="mktCoinEntitlement" style="font-size:1.45rem; font-weight:800; color:#10b981; margin-top:4px;">0</div>
              <div id="mktLifetimeSpent" style="font-size:0.72rem; color:var(--text-muted); margin-top:2px;">Spent: 0</div>
            </div>
            <div style="background:var(--surface-alt); padding:12px; border-radius:10px;">
              <div style="font-size:0.72rem; color:var(--text-secondary); font-weight:700;">COIN DEBT</div>
              <div id="mktCoinDebt" style="font-size:1.45rem; font-weight:800; color:var(--text); margin-top:4px;">0</div>
              <div id="mktDebtHint" style="font-size:0.72rem; color:var(--text-muted); margin-top:2px;">Clear standing</div>
            </div>
          </div>
        </div>

        <!-- Product Catalog -->
        <div class="card" style="padding:18px; margin-bottom:16px;">
          <div class="card-header" style="margin-bottom:12px;">
            <span class="card-title">🛒 Time-Limited App Packages</span>
          </div>
          <div id="mktProductsGrid" style="display:grid; grid-template-columns:repeat(auto-fit, minmax(240px, 1fr)); gap:14px;">
            Loading marketplace catalog...
          </div>
        </div>

        <!-- My Packages -->
        <div class="card" style="padding:18px; margin-bottom:16px;">
          <div class="card-header" style="margin-bottom:12px;">
            <span class="card-title">🎟️ Purchased Packages &amp; Active Timers</span>
          </div>
          <div id="mktPurchasesList" style="display:flex; flex-direction:column; gap:10px;">
            No packages purchased yet.
          </div>
        </div>

        <!-- Immutable Coin Transactions -->
        <div class="card" style="padding:18px;">
          <div class="card-header" style="margin-bottom:12px;">
            <span class="card-title">📜 Coin Ledger History (Immutable)</span>
          </div>
          <div id="mktTransactionsList" style="display:flex; flex-direction:column; gap:8px;">
            No Coin transactions yet.
          </div>
        </div>
      </section>
"""


ADMIN_MARKETPLACE_HTML = """
        <!-- 7B. MARKETPLACE & COINS ADMIN SETTINGS -->
        <div class="card" style="margin-bottom:16px; border-color:rgba(245, 158, 11, 0.35);" id="adminMarketplaceSettingsCard">
          <div class="card-header" style="display:flex; justify-content:space-between; align-items:center; flex-wrap:wrap; gap:8px;">
            <div>
              <span class="card-title">🪙 Coins Conversion &amp; Marketplace Pricing</span>
              <div style="font-size:0.74rem; color:var(--text-secondary); margin-top:2px;">
                Configure eligible points threshold per Coin, activation window (days), and package prices.
              </div>
            </div>
          </div>
          <div style="display:grid; grid-template-columns:repeat(auto-fit, minmax(180px, 1fr)); gap:10px; margin-bottom:12px;">
            <label style="font-size:0.76rem; color:var(--text-muted);">Points per 1 Coin:
              <input type="number" id="adminMktThreshold" value="150" min="1" style="width:100%; background:var(--surface-alt); border:1px solid var(--border); border-radius:6px; padding:7px; color:var(--text); margin-top:4px;">
            </label>
            <label style="font-size:0.76rem; color:var(--text-muted);">Activation Window (days):
              <input type="number" id="adminMktWinDays" value="7" min="1" style="width:100%; background:var(--surface-alt); border:1px solid var(--border); border-radius:6px; padding:7px; color:var(--text); margin-top:4px;">
            </label>
            <label style="font-size:0.76rem; color:var(--text-muted);">YouTube 15m (Coins):
              <input type="number" id="adminMktPriceYt" value="2" min="1" style="width:100%; background:var(--surface-alt); border:1px solid var(--border); border-radius:6px; padding:7px; color:var(--text); margin-top:4px;">
            </label>
            <label style="font-size:0.76rem; color:var(--text-muted);">Instagram 15m (Coins):
              <input type="number" id="adminMktPriceIg" value="2" min="1" style="width:100%; background:var(--surface-alt); border:1px solid var(--border); border-radius:6px; padding:7px; color:var(--text); margin-top:4px;">
            </label>
            <label style="font-size:0.76rem; color:var(--text-muted);">Social Combo (Coins):
              <input type="number" id="adminMktPriceCombo" value="3" min="1" style="width:100%; background:var(--surface-alt); border:1px solid var(--border); border-radius:6px; padding:7px; color:var(--text); margin-top:4px;">
            </label>
          </div>
          <div style="display:flex; justify-content:flex-end;">
            <button type="button" class="btn btn-primary btn-sm" onclick="saveMarketplaceAdminSettingsUI()">Save Marketplace Pricing</button>
          </div>
        </div>
"""


MARKETPLACE_JS = """
<script>
async function refreshMarketplaceUI(showToastFlag) {
  try {
    const res = await fetch('/api/marketplace/overview?account_id=user_lok');
    const data = await res.json();
    if (!data || !data.success) return;
    const w = data.wallet || {};
    const avail = Number(w.available_coins || 0);
    const badge = document.getElementById('marketplaceCoinNavBadge');
    if (badge) badge.textContent = avail + ' 🪙';
    const setTxt = (id, v) => { const el = document.getElementById(id); if (el) el.textContent = String(v); };
    setTxt('mktThresholdLabel', w.conversion_threshold_points || 150);
    setTxt('mktAvailableCoins', avail);
    setTxt('mktEligiblePoints', w.current_eligible_points_balance || 0);
    setTxt('mktPointsToNext', (w.points_to_next_coin || 150) + ' pts to next Coin');
    setTxt('mktCoinEntitlement', w.eligible_coin_entitlement || 0);
    setTxt('mktLifetimeSpent', 'Spent: ' + (w.lifetime_coins_spent || 0));
    const debt = Number(w.coin_debt || 0);
    setTxt('mktCoinDebt', debt);
    const debtEl = document.getElementById('mktCoinDebt');
    if (debtEl) debtEl.style.color = debt > 0 ? '#ef4444' : '#10b981';
    setTxt('mktDebtHint', debt > 0 ? 'Debt must clear before spending new Coins' : 'Clear standing');

    const grid = document.getElementById('mktProductsGrid');
    if (grid) {
      const products = data.products || [];
      grid.innerHTML = products.map(p => {
        const disabled = (debt > 0 || avail < p.price_coins);
        return `
          <div style="background:var(--surface-alt); border:1px solid var(--border); border-radius:12px; padding:14px; display:flex; flex-direction:column; justify-content:space-between;">
            <div>
              <div style="display:flex; justify-content:space-between; align-items:center; margin-bottom:6px;">
                <strong style="color:var(--text); font-size:0.96rem;">${escapeHtml(p.name)}</strong>
                <span class="badge" style="background:rgba(245,158,11,0.15); color:#f59e0b;">${p.price_coins} Coins</span>
              </div>
              <div style="font-size:0.78rem; color:var(--text-secondary); margin-bottom:10px;">${escapeHtml(p.description)}</div>
              <div style="font-size:0.72rem; color:var(--text-muted); margin-bottom:10px;">Apps: ${(p.app_scopes || []).join(', ')} · ${p.duration_minutes || 15} min/app</div>
            </div>
            <button type="button" class="btn btn-primary btn-sm" ${disabled ? 'disabled style="opacity:0.5; cursor:not-allowed;"' : ''} onclick="buyMarketplaceProductUI('${escapeHtml(p.product_id)}')">
              ${debt > 0 ? 'Clear Coin Debt' : (avail < p.price_coins ? 'Need ' + p.price_coins + ' Coins' : 'Buy for ' + p.price_coins + ' Coins')}
            </button>
          </div>
        `;
      }).join('') || '<div>No Marketplace products active.</div>';
    }

    const purEl = document.getElementById('mktPurchasesList');
    if (purEl) {
      const list = data.purchases || [];
      purEl.innerHTML = list.map(p => {
        const remMap = p.remaining_seconds_by_app || {};
        const remText = Object.entries(remMap).map(([k, v]) => `${k}: ${Math.floor(v/60)}m ${v%60}s`).join(' · ');
        const canRefund = (p.status === 'ACTIVATION_PENDING' || p.status === 'PURCHASED') && Number(p.total_consumed_seconds || 0) === 0;
        return `
          <div style="background:var(--surface-alt); border:1px solid var(--border); border-radius:10px; padding:12px; display:flex; justify-content:space-between; align-items:center; flex-wrap:wrap; gap:8px;">
            <div>
              <div style="font-weight:700; color:var(--text);">${escapeHtml(p.product_name)} <span class="badge" style="margin-left:6px; font-size:0.68rem;">${escapeHtml(p.status)}</span></div>
              <div style="font-size:0.76rem; color:var(--text-secondary); margin-top:2px;">Remaining: ${escapeHtml(remText)} · Paid: ${p.price_coins_paid} Coins</div>
              <div style="font-size:0.70rem; color:var(--text-muted);">Expires if unused: ${escapeHtml((p.activation_expires_at || '').slice(0, 16))}</div>
            </div>
            ${canRefund ? `<button type="button" class="btn btn-outline btn-sm" onclick="refundMarketplacePurchaseUI('${escapeHtml(p.purchase_id)}')">Refund Unused</button>` : ''}
          </div>
        `;
      }).join('') || '<div style="color:var(--text-secondary); font-size:0.84rem;">No Marketplace packages purchased yet.</div>';
    }

    const txEl = document.getElementById('mktTransactionsList');
    if (txEl) {
      const txs = data.transactions || [];
      txEl.innerHTML = txs.map(t => `
        <div style="background:var(--surface-alt); padding:9px 12px; border-radius:8px; display:flex; justify-content:space-between; font-size:0.80rem;">
          <div><strong>${escapeHtml(t.description || t.tx_type)}</strong><div style="font-size:0.70rem; color:var(--text-muted);">${escapeHtml((t.created_at || '').slice(0, 19))}</div></div>
          <div style="font-weight:800; color:${t.coins_delta >= 0 ? '#10b981' : '#f59e0b'};">${t.coins_delta >= 0 ? '+' : ''}${t.coins_delta} 🪙</div>
        </div>
      `).join('') || '<div style="color:var(--text-secondary); font-size:0.84rem;">No Coin ledger transactions yet.</div>';
    }

    if (showToastFlag && typeof showToast === 'function') showToast('Marketplace synced', 'info');
  } catch (err) {
    console.warn('refreshMarketplaceUI error:', err);
  }
}

async function buyMarketplaceProductUI(productId) {
  const idem = 'web_pur_' + Date.now() + '_' + Math.random().toString(36).slice(2, 8);
  const res = await fetch('/api/marketplace/purchase', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ product_id: productId, idempotency_key: idem, account_id: 'user_lok' })
  });
  const data = await res.json();
  if (data.success) {
    if (typeof showToast === 'function') showToast('Package purchased (starts on first use)', 'success');
    await refreshMarketplaceUI(false);
  } else {
    if (typeof showToast === 'function') showToast(data.error || 'Purchase rejected', 'err');
  }
}

async function refundMarketplacePurchaseUI(purchaseId) {
  const idem = 'web_ref_' + purchaseId + '_' + Date.now();
  const res = await fetch('/api/marketplace/refund', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ purchase_id: purchaseId, idempotency_key: idem, account_id: 'user_lok' })
  });
  const data = await res.json();
  if (data.success) {
    if (typeof showToast === 'function') showToast('Coins refunded', 'success');
    await refreshMarketplaceUI(false);
  } else {
    if (typeof showToast === 'function') showToast(data.error || 'Refund rejected', 'err');
  }
}

async function saveMarketplaceAdminSettingsUI() {
  const threshold = parseInt(document.getElementById('adminMktThreshold')?.value) || 150;
  const winDays = parseInt(document.getElementById('adminMktWinDays')?.value) || 7;
  const pYt = parseInt(document.getElementById('adminMktPriceYt')?.value) || 2;
  const pIg = parseInt(document.getElementById('adminMktPriceIg')?.value) || 2;
  const pCombo = parseInt(document.getElementById('adminMktPriceCombo')?.value) || 3;
  const res = await fetch('/api/marketplace/admin/settings', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({
      account_id: 'user_lok',
      conversion_threshold_points: threshold,
      activation_window_days: winDays,
      products: [
        { product_id: 'mkt_youtube_15m', price_coins: pYt },
        { product_id: 'mkt_instagram_15m', price_coins: pIg },
        { product_id: 'mkt_social_combo_15m', price_coins: pCombo }
      ]
    })
  });
  const data = await res.json();
  if (data.success && typeof showToast === 'function') {
    showToast('Marketplace settings saved', 'success');
    refreshMarketplaceUI(false);
  }
}

document.addEventListener('DOMContentLoaded', () => { setTimeout(() => refreshMarketplaceUI(false), 600); });
</script>
"""


def augment_marketplace(html: str) -> str:
    home_group = '<section class="secondary-route-group" data-section="home"'
    if 'data-route-id="marketplace"' not in html:
        group_start = html.find(home_group)
        group_end = html.find('</section>', group_start) if group_start >= 0 else -1
        if group_end >= 0:
            html = html[:group_end] + MARKETPLACE_ROUTE_BUTTON + '\n        ' + html[group_end:]
        elif 'id="nav-item-marketplace"' not in html:
            html = html.replace(
                '<button class="nav-item" id="nav-item-health"',
                MARKETPLACE_NAV_BUTTON + '\n      <button class="nav-item" id="nav-item-health"',
                1,
            )
    if 'id="page-marketplace"' not in html:
        html = html.replace(
            '<section class="app-page" id="page-health">',
            MARKETPLACE_PAGE_HTML + '\n      <section class="app-page" id="page-health">',
            1,
        )
    if 'id="adminMarketplaceSettingsCard"' not in html:
        html = html.replace(
            '<!-- 8. ADMINISTRATOR ACCESS KEY MANAGEMENT -->',
            ADMIN_MARKETPLACE_HTML + '\n        <!-- 8. ADMINISTRATOR ACCESS KEY MANAGEMENT -->',
            1,
        )
    marketplace_refresh_hook = "if (pageId === 'marketplace' && typeof refreshMarketplaceUI === 'function') refreshMarketplaceUI();"
    old_marketplace_refresh_hook = "if (pageId === 'marketplace') { refreshMarketplaceUI(); }"
    if marketplace_refresh_hook not in html:
        if old_marketplace_refresh_hook in html:
            html = html.replace(old_marketplace_refresh_hook, marketplace_refresh_hook, 1)
        else:
            html = html.replace(
                "if (pageId === 'health') { refreshHealthUI(); }",
                "if (pageId === 'health') { refreshHealthUI(); }\n  " + marketplace_refresh_hook,
                1,
            )
    if 'async function refreshMarketplaceUI' not in html:
        html = html.replace('</body>', MARKETPLACE_JS + '\n</body>', 1)
    return html
