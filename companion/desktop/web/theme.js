"use strict";
(() => {
  const defaults = Object.freeze({
    mode:"system", material:"glass", preset:"ice", accent:"", background:"", picture:"",
    glass:80, blur:18, radius:12, font:15, density:"balanced", animations:true, animation:85
  });
  const $ = id => document.getElementById(id);
  const root = document.documentElement;
  const darkSystem = matchMedia("(prefers-color-scheme: dark)");
  const reducedMotion = matchMedia("(prefers-reduced-motion: reduce)");
  const reducedGlass = matchMedia("(prefers-reduced-transparency: reduce)");
  const forcedColors = matchMedia("(forced-colors: active)");
  const lowResources = (navigator.hardwareConcurrency || 4) <= 2 || (navigator.deviceMemory || 4) <= 2;
  const sliderUnits = {glass:"%", blur:" px", radius:" px", font:" px", animation:"%"};
  const densitySpacing = {compact:8, balanced:12, roomy:17};
  const validColor = value => typeof value === "string" && /^#[a-f\d]{6}$/i.test(value);
  const validPicture = value => typeof value === "string" &&
    value.length <= "data:image/jpeg;base64,".length + Math.ceil((448 << 10) / 3) * 4 && /^data:image\/jpeg;base64,[a-z0-9+/]+={0,2}$/i.test(value);
  let saved = {...defaults};
  let draft = null;
  let generation = 0;
  let importing = false;
  let saving = false;

  const rgb = hex => [1,3,5].map(i => parseInt(hex.slice(i,i+2),16));
  const hex = c => "#" + c.map(channel => Math.round(channel).toString(16).padStart(2,"0")).join("");
  const mix = (a,b,t) => a.map((c,i) => c*(1-t)+b[i]*t);
  function luminance(color) {
    return color.map(n => n/255).map(n => n <= .04045 ? n/12.92 : ((n+.055)/1.055)**2.4)
      .reduce((sum,n,i) => sum+n*[.2126,.7152,.0722][i],0);
  }
  function contrast(a,b) {
    const x=luminance(a), y=luminance(b);
    return (Math.max(x,y)+.05)/(Math.min(x,y)+.05);
  }
  const computedHex = (key,fallback) => {
    const color = getComputedStyle(root).getPropertyValue(key).trim();
    return validColor(color) ? color : fallback;
  };

  function apply(value) {
    const dark = value.mode === "dark" || value.mode === "system" && darkSystem.matches;
    const quiet = reducedMotion.matches || !value.animations || value.animation === 0;
    const blurAvailable = !lowResources && !reducedGlass.matches && !forcedColors.matches &&
      CSS.supports("backdrop-filter","blur(1px)");
    root.dataset.mode = dark ? "dark" : "light";
    root.dataset.material = value.material;
    root.dataset.preset = value.preset;
    root.dataset.motion = quiet ? "off" : "on";
    root.dataset.blurOk = String(blurAvailable && value.blur > 0);
    root.dataset.picture = String(validPicture(value.picture));
    const stylesheet = [...document.styleSheets].find(sheet => sheet.href &&
      new URL(sheet.href,location.href).pathname === "/style.css");
    // Use the external same-origin rule. No inline style or CSP relaxation.
    const style = stylesheet?.cssRules[0]?.style;
    if (!style) return {blurAvailable};
    const base = rgb(computedHex("--base",dark ? "#111a2b" : "#f4f8ff"));
    const paper = rgb(computedHex("--paper",dark ? "#1a2a43" : "#fcfdff"));
    const ink = rgb(computedHex("--ink",dark ? "#e9f2ff" : "#162745"));
    // Preserve legibility with arbitrary background colors by toning them toward
    // the selected preset, and contrast-adjust custom accent text separately.
    const canvas = validColor(value.background) ? mix(base,rgb(value.background),dark ? .19 : .25) : base;
    let accent = null, accentText = null, label = null;
    if (validColor(value.accent)) {
      accent = rgb(value.accent);
      const white = [255,255,255], black = [0,0,0];
      label = contrast(accent,white) >= contrast(accent,black) ? white : black;
      accentText = accent;
      for (let i=1; i<=10 && [canvas,paper].some(bg => contrast(accentText,bg) < 4.5); i++) {
        accentText = mix(accent,ink,i/10);
      }
    }
    const styles = {
      "--user-accent-bg":accent && hex(accent),
      "--user-accent-ink":accentText && hex(accentText),
      "--user-accent-label":label && hex(label),
      "--user-canvas":validColor(value.background) && hex(canvas),
      "--user-wallpaper":validPicture(value.picture) && 'url("' + value.picture + '")',
      "--ui-font":value.font+"px",
      "--ui-radius":value.radius+"px",
      "--ui-space":(densitySpacing[value.density] || densitySpacing.balanced)+"px",
      "--ui-glass":value.glass+"%",
      "--ui-blur":value.blur+"px",
      "--ui-motion":Math.round(190*value.animation/100)+"ms"
    };
    for (const [key,val] of Object.entries(styles)) {
      if (val) style.setProperty(key,val);
      else style.removeProperty(key);
    }
    return {blurAvailable};
  }

  function input(name) { return $("appearance-form").elements.namedItem(name); }

  function showStatus(message="", error=false) {
    const status = $("appearance-status");
    status.textContent = message;
    status.className = error ? "error" : "";
  }

  function updatePreview(syncFields=false) {
    if (!draft) return;
    const {blurAvailable} = apply(draft);
    if (syncFields) {
      for (const key of ["mode","material","preset","density",...Object.keys(sliderUnits)]) input(key).value = draft[key];
      input("animations").checked = draft.animations;
    }
    input("accent").value = draft.accent || computedHex("--accent","#235fa3");
    input("background").value = draft.background || computedHex("--base","#f4f8ff");
    for (const key in sliderUnits) $("out-"+key).value = draft[key] + sliderUnits[key];
    input("blur").disabled = draft.material !== "glass" || !blurAvailable;
    input("glass").disabled = draft.material !== "glass";
    input("animation").disabled = !draft.animations || reducedMotion.matches;
    $("wallpaper-clear").disabled = saving || !draft.picture && !importing;
    $("appearance-save").disabled = saving || importing;
    $("appearance-reset").disabled = saving;
    $("appearance-file").disabled = saving;
    $("accent-auto").disabled = saving;
    $("background-auto").disabled = saving;
    $("appearance-cancel").disabled = saving;
    $("appearance-hint").textContent = !blurAvailable && draft.material === "glass" ?
      "此环境使用轻量玻璃，无需背景模糊。其余调整实时预览。" :
      "调整即预览，保存后应用到这台电脑。";
  }

  async function compressPicture(file) {
    if (!["image/png","image/jpeg","image/webp"].includes(file.type) || file.size > (12<<20)) {
      throw new Error("请选择小于 12 MiB 的 PNG、JPEG 或 WebP 图片");
    }
    const raw = await new Promise((resolve,reject) => {
      const reader = new FileReader();
      reader.onload = () => resolve(reader.result);
      reader.onerror = () => reject(new Error("不能读取背景图片"));
      reader.readAsDataURL(file);
    });
    const image = new Image();
    image.src = raw;
    await image.decode();
    const {naturalWidth:w,naturalHeight:h} = image;
    if (!w || !h || Math.max(w,h)>8192 || w*h>24e6) throw new Error("图片尺寸太大，请先缩小");
    const canvas = document.createElement("canvas");
    const scale = Math.min(1,1440/Math.max(w,h));
    canvas.width = Math.max(1,Math.round(w*scale));
    canvas.height = Math.max(1,Math.round(h*scale));
    const ctx = canvas.getContext("2d");
    ctx.fillStyle = "#c5cfe0";
    ctx.fillRect(0,0,canvas.width,canvas.height);
    ctx.drawImage(image,0,0,canvas.width,canvas.height);
    for (const quality of [.87,.72,.55,.39,.27]) {
      const encoded = canvas.toDataURL("image/jpeg",quality);
      if (validPicture(encoded)) return encoded;
    }
    throw new Error("图片压缩失败，请换一张");
  }

  function init(api) {
    const dialog = $("appearance-dialog");
    const form = $("appearance-form");
    const pending = api.load().then(result => {
      saved = {...defaults,...result};
      if (!draft) apply(saved);
    }).catch(() => {
      // The rest of the app remains usable if the local theme store is unavailable.
    });
    $("appearance").onclick = async () => {
      await pending;
      if (dialog.open) return;
      draft = {...saved};
      updatePreview(true);
      showStatus();
      dialog.showModal();
    };
    $("appearance-cancel").onclick = () => dialog.close();
    dialog.addEventListener("cancel",event => { if (saving) event.preventDefault(); });
    dialog.addEventListener("close",() => {
      generation++;
      draft = null;
      importing = false;
      apply(saved);
    });
    form.addEventListener("input",event => {
      const {name, value, checked} = event.target;
      if (!draft || saving || !Object.hasOwn(defaults,name)) return;
      draft[name] = name === "animations" ? checked : name in sliderUnits ? Number(value) : value;
      updatePreview();
    });
    $("accent-auto").onclick = () => { draft.accent=""; updatePreview(); };
    $("background-auto").onclick = () => { draft.background=""; updatePreview(); };
    $("wallpaper-clear").onclick = () => {
      generation++;
      importing = false;
      draft.picture = "";
      updatePreview();
      showStatus("背景图片已移除。");
    };
    $("appearance-reset").onclick = () => {
      generation++;
      importing = false;
      draft = {...defaults};
      updatePreview(true);
      showStatus("已恢复默认预览。点保存以应用，或取消以保留原主题。");
    };
    $("appearance-file").onchange = async event => {
      const file = event.target.files[0];
      event.target.value = "";
      if (!file || !draft) return;
      const request = ++generation;
      importing = true;
      updatePreview();
      showStatus("正在缩小本地图片…");
      try {
        const picture = await compressPicture(file);
        if (generation !== request || !draft) return;
        draft.picture = picture;
        showStatus("背景图片已就绪，保存后生效。");
      } catch (error) {
        if (generation === request) showStatus(error.message || "无法读取背景图片",true);
      } finally {
        if (generation === request) {
          importing = false;
          updatePreview();
        }
      }
    };
    form.onsubmit = async event => {
      event.preventDefault();
      if (saving || importing || !draft) return;
      saving = true;
      updatePreview();
      showStatus("正在保存…");
      try {
        saved = await api.save({...draft});
        dialog.close();
        api.notice("外观已保存");
      } catch (error) {
        showStatus(error.message,true);
      } finally {
        saving = false;
        updatePreview();
      }
    };
    for (const query of [darkSystem,reducedMotion,reducedGlass,forcedColors]) {
      query.addEventListener("change",() => { if (draft) updatePreview(); else apply(saved); });
    }
    apply(saved);
  }

  window.AndmoreAppearance = {init};
})();
