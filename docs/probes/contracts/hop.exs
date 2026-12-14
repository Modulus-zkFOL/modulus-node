alias Zkfol.{Statement, Pipeline, Lay, Uair, Prover, Interpretation}
{:ok, st, _} = Pipeline.run(Pipeline.default(), %Statement{rels: [Examples.EAl.hop_rel()], args: [16]})
w = Statement.witness(st)
IO.inspect(Interpretation.rows(w), label: "hop witness rows", charlists: :as_lists)
IO.inspect(Lay.claims(Statement.lay(st), [1]), label: "claims opened by parameter")
# The testnet spend's shape: one raw claim on n, declared length 2.
{:ok, uair} = Uair.emit(Statement.pred(st), w, [{"n", 1, 2}], 2)
IO.inspect({uair.num_public, uair.rows}, label: "num_public, rows")
{:ok, _, _} = Prover.prove_uair(uair, name: :hop_honest, timeout: :infinity)
IO.puts("honest: proved")
n = length(hd(uair.columns))
for col <- uair.num_public..(length(uair.columns) - 1) do
  forged = %{uair | columns: List.replace_at(uair.columns, col, List.duplicate(0, n))}
  verdict = case Prover.prove_uair(forged, name: :hop_forged, timeout: :infinity) do
    {:ok, _, _} -> "PROVED"
    {:error, {reason, _}} -> to_string(reason)
  end
  IO.puts("witness column #{col} (row #{inspect(Enum.at(uair.rows, col))}) zeroed: #{verdict}")
end
