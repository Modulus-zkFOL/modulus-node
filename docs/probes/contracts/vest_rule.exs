limbs = fn pre -> for i <- 1..8, do: "#{pre}#{i}" end
s = limbs.("s"); c = limbs.("c"); b = limbs.("b")
# Beneficiary script hash, as eight 32-bit words fixed in the rule.
ben = for i <- 1..8, do: 0x9000_0000 + i * 7919
public = ~w(h next v v2 next2 pv) ++ s ++ c ++ b
params = public ++ ~w(hi lo ph pl)

src = """
defmodule VestFull do
  use Zkfol.Lang
  def rule(cap, period) do
    rel :vest do
      vest(#{Enum.join(params, ", ")}) do
        h >= next
        v = v2 + pv
        pv = 1 + ph * 4294967296 + pl
        ph >= 0
        pl >= 0
        pl < 4294967296
        ^cap = pv + hi * 4294967296 + lo
        hi >= 0
        lo >= 0
        lo < 4294967296
        next2 = next + ^period
#{Enum.map_join(Enum.zip(c, s), "\n", fn {x, y} -> "        #{x} = #{y}" end)}
#{Enum.map_join(Enum.zip(b, ben), "\n", fn {x, k} -> "        #{x} = #{k}" end)}
      end
    end
  end
end
"""
Code.compile_string(src)
cap = 1_000_000_000_000   # 1000 ERG per period, past the 32-bit slack
period = 720
rule = apply(VestFull, :rule, [cap, period])
self_script = for i <- 1..8, do: 0x1000_0000 + i


defmodule VestProbe do
  def honest() do
    cap = 1_000_000_000_000
    self_script = for i <- 1..8, do: 0x1000_0000 + i
    ben = for i <- 1..8, do: 0x9000_0000 + i * 7919
    {h, next, v, pv} = {1000, 900, 5_000_000_000_000, 250_000_000_000}
    context = [h, next, v, v - pv, next + 720, pv] ++ self_script ++ self_script ++ ben
    d = cap - pv
    args = context ++ [div(d, 4294967296), rem(d, 4294967296), div(pv - 1, 4294967296), rem(pv - 1, 4294967296)]
    public = ~w(h next v v2 next2 pv)a ++ for(p <- ~w(s c b), i <- 1..8, do: String.to_atom("#{p}#{i}"))
    {apply(VestFull, :rule, [cap, 720]), public, args}
  end
end
