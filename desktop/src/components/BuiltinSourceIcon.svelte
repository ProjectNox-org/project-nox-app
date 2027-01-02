<script lang="ts">
  interface Props {
    kind: 'local' | 'telegram';
    size?: number;
  }

  let { kind, size = 48 }: Props = $props();
</script>

<div
  class="builtin-src-icon"
  style={`width:${size}px;height:${size}px;border-radius:12px;overflow:hidden;flex-shrink:0;display:flex;align-items:center;justify-content:center`}
  aria-hidden="true"
>
  {#if kind === 'telegram'}
    <!-- Exact Android vector: app/src/main/res/drawable/ic_source_telegram.xml -->
    <svg width={size} height={size} viewBox="0 0 48 48" xmlns="http://www.w3.org/2000/svg">
      <path fill="#229ED9" d="M24,2C11.85,2 2,11.85 2,24s9.85,22 22,22 22,-9.85 22,-22S36.15,2 24,2z" />
      <path fill="#B8E4F7" d="M19.8,33.8c-0.78,0 -0.65,-0.3 -0.92,-1.04L16.6,25.25l17.55,-10.42" />
      <path fill="#DCEFF9" d="M19.8,33.8c0.6,0 0.87,-0.28 1.21,-0.6l3.22,-3.13 -4.02,-2.42" />
      <path fill="#FFFFFF" d="M20.21,27.65l9.73,7.19c1.11,0.61 1.91,0.3 2.19,-1.03l3.96,-18.67c0.41,-1.63 -0.62,-2.37 -1.69,-1.88L11.12,22.22c-1.59,0.64 -1.58,1.52 -0.29,1.92l5.97,1.86 13.84,-8.73c0.65,-0.4 1.25,-0.18 0.76,0.25" />
    </svg>
  {:else}
    <!-- Exact Android vector: app/src/main/res/drawable/ic_source_local_nox.xml -->
    <svg width={size} height={size} viewBox="0 0 48 48" xmlns="http://www.w3.org/2000/svg">
      <path fill="#161020" d="M12,3h24c4.97,0 9,4.03 9,9v24c0,4.97 -4.03,9 -9,9H12c-4.97,0 -9,-4.03 -9,-9V12c0,-4.97 4.03,-9 9,-9z" />
      <path fill="none" stroke="#8B5CF6" stroke-width="2" d="M12,4h24c4.42,0 8,3.58 8,8v24c0,4.42 -3.58,8 -8,8H12c-4.42,0 -8,-3.58 -8,-8V12c0,-4.42 3.58,-8 8,-8z" />
      <path fill="#2D1F47" d="M11,15c0,-1.66 1.34,-3 3,-3h7l2.5,3H34c1.66,0 3,1.34 3,3v16c0,1.66 -1.34,3 -3,3H14c-1.66,0 -3,-1.34 -3,-3V15z" />
      <path fill="#EDE9FE" d="M24,22.2c-2.2,-1.1 -4.9,-1.3 -7.5,-0.5v10.2c2.5,-0.7 5.2,-0.5 7.5,0.6V22.2z" />
      <path fill="#DDD6FE" d="M24,22.2c2.2,-1.1 4.9,-1.3 7.5,-0.5v10.2c-2.5,-0.7 -5.2,-0.5 -7.5,0.6V22.2z" />
      <path fill="#F59E0B" d="M34.5,11.5l1.1,2.2 2.4,0.35 -1.75,1.7 0.41,2.42 -2.16,-1.14 -2.16,1.14 0.41,-2.42 -1.75,-1.7 2.4,-0.35z" />
    </svg>
  {/if}
</div>
