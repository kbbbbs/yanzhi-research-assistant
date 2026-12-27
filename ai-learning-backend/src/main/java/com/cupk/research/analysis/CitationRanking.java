package com.cupk.research.analysis;

import java.util.*;

/** Rank each weak component separately. Topic links never enter this adjacency list. */
final class CitationRanking {
    private CitationRanking() {}
    static final double TOLERANCE=1e-6;
    static final int LIMIT=100;
    private record Scores(double[] values,int iterations,boolean converged) {}

    static double[] pageRank(List<Set<Integer>> links) {
        return scores(links,LIMIT).values();
    }

    static List<Map<String,Object>> assign(List<Map<String,Object>> nodes,List<Set<Integer>> links,int limit) {
        int n=nodes.size();
        var adjacent=new ArrayList<Set<Integer>>();
        int[] incoming=new int[n];
        for(int i=0;i<n;i++) adjacent.add(new TreeSet<>());
        for(int source=0;source<n;source++) for(int target:links.get(source)) {
            adjacent.get(source).add(target);
            adjacent.get(target).add(source);
            incoming[target]++;
        }
        var components=new ArrayList<Map<String,Object>>();
        var seen=new boolean[n];
        for(int start=0;start<n;start++) {
            if(seen[start]) continue;
            var members=new ArrayList<Integer>();
            members.add(start);
            seen[start]=true;
            for(int i=0;i<members.size();i++) for(int next:adjacent.get(members.get(i))) {
                if(!seen[next]) { seen[next]=true;members.add(next); }
            }
            int size=members.size();
            var index=new HashMap<Integer,Integer>();
            for(int i=0;i<size;i++) index.put(members.get(i),i);
            var local=new ArrayList<Set<Integer>>();
            for(int member:members) {
                var targets=new TreeSet<Integer>();
                for(int target:links.get(member)) targets.add(index.get(target));
                local.add(targets);
            }
            var value=scores(local,limit);
            double[] between=betweenness(local);
            var sorted=new ArrayList<>(members);
            sorted.sort(Comparator.<Integer>comparingDouble(i->value.converged() ? value.values()[index.get(i)] : 0)
                    .reversed().thenComparingInt(i->-incoming[i])
                    .thenComparing(i->nodes.get(i).get("id").toString()));
            int root=sorted.stream().filter(i->incoming[i]>0).findFirst().orElse(-1);
            int component=components.size()+1;
            for(int pos=0;pos<size;pos++) {
                int i=sorted.get(pos);
                Map<String,Object> node=nodes.get(i);
                node.put("component",component);
                node.put("position",pos+1);
                node.put("converged",value.converged());
                node.put("rank",size==1 ? 0.0 : value.values()[index.get(i)]);
                node.put("betweenness",between[index.get(i)]);
                node.put("inDegree",incoming[i]);
                node.put("outDegree",links.get(i).size());
                node.put("role",size==1?"ISOLATED":i==root?"FOUNDATION":incoming[i]==0?"DERIVED":"BRIDGE");
            }
            components.add(Map.of("id",component,"size",size,"iterations",value.iterations(),
                    "converged",value.converged(),"sort",value.converged()?"PAGERANK":"IN_DEGREE",
                    "foundation",root<0?"":nodes.get(root).get("id")));
        }
        return components;
    }

    private static Scores scores(List<Set<Integer>> adjacency, int maxIterations) {
        int n = adjacency.size();
        double[] rank = new double[n];
        if (n == 0) return new Scores(rank,0,true);
        Arrays.fill(rank, 1.0 / n);
        for (int iteration = 0; iteration < maxIterations; iteration++) {
            double dangling = 0;
            for (int i = 0; i < n; i++) if (adjacency.get(i).isEmpty()) dangling += rank[i];
            double[] next = new double[n];
            Arrays.fill(next, (1 - .85) / n + .85 * dangling / n);
            for (int i = 0; i < n; i++) for (int target : adjacency.get(i)) next[target] += .85 * rank[i] / adjacency.get(i).size();
            double delta = 0;
            for (int i = 0; i < n; i++) delta += Math.abs(next[i] - rank[i]);
            rank = next;
            if (delta < TOLERANCE) return new Scores(next,iteration+1,true);
        }
        return new Scores(rank,maxIterations,false);
    }

    private static double[] betweenness(List<Set<Integer>> adjacency) {
        int n = adjacency.size();
        double[] result = new double[n];
        for (int source = 0; source < n; source++) {
            List<List<Integer>> predecessors = new ArrayList<>();
            for (int i = 0; i < n; i++) predecessors.add(new ArrayList<>());
            int[] distance = new int[n]; Arrays.fill(distance, -1); distance[source] = 0;
            double[] count = new double[n]; count[source] = 1;
            ArrayDeque<Integer> queue = new ArrayDeque<>(); queue.add(source);
            List<Integer> stack = new ArrayList<>();
            while (!queue.isEmpty()) {
                int vertex = queue.remove(); stack.add(vertex);
                for (int target : adjacency.get(vertex)) {
                    if (distance[target] < 0) { distance[target] = distance[vertex] + 1; queue.add(target); }
                    if (distance[target] == distance[vertex] + 1) { count[target] += count[vertex]; predecessors.get(target).add(vertex); }
                }
            }
            double[] dependency = new double[n];
            for (int index = stack.size() - 1; index >= 0; index--) {
                int target = stack.get(index);
                for (int prior : predecessors.get(target)) dependency[prior] += count[prior] / count[target] * (1 + dependency[target]);
                if (target != source) result[target] += dependency[target];
            }
        }
        if (n > 2) for (int i = 0; i < n; i++) result[i] /= (n - 1.0) * (n - 2.0);
        return result;
    }
}
