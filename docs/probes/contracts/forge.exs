# A prover that lies: take the honest trace and change one context column, then prove.
alias Zkfol.{Statement, Pipeline, Lay, Uair, Interpretation, Prover}
Code.require_file(System.fetch_env!("OUT") <> "/vest_rule.exs")
{rule, public, args} = VestProbe.honest()
{:ok, st, _} = Pipeline.run(Pipeline.default(), %Statement{rels: [rule], args: args})
{:ok, claims} = Lay.claims(Statement.lay(st), public)
w = Statement.witness(st)
{:ok, uair} = Uair.emit(Statement.pred(st), w, claims, Interpretation.len(w))
{:ok, _r, _} = Prover.prove_uair(uair, name: :honest, timeout: :infinity)
IO.puts("honest trace: proved")
names = Enum.map(claims, &elem(&1, 0))
for {name, col} <- Enum.with_index(names), delta <- [1, -1] do
  forged = %{uair | columns: List.update_at(uair.columns, col, fn cells -> Enum.map(cells, &(&1 + delta)) end)}
  verdict =
    case Prover.prove_uair(forged, name: :forged, timeout: :infinity) do
      {:ok, _, _} -> "PROVED"
      {:error, {reason, _}} -> to_string(reason)
    end
  {name, delta, verdict}
end
|> Enum.group_by(&elem(&1, 2), &{elem(&1, 0), elem(&1, 1)})
|> Enum.each(fn {verdict, which} -> IO.puts("#{verdict}: #{length(which)} forgeries #{if verdict == "PROVED", do: inspect(which), else: ""}") end)
